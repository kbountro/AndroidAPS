function basal_activity_drag_fit_PoolCompartment(basal_profile)

% 1. Load the file (adjust 'filename.csv' to your actual file name)
data_table = readtable('basal_profile_Lyu_Pool.csv');

% 2. Extract the second column, skipping the first element
% Use curly braces {} to extract the data as a vector/array
basal_profile = data_table{1:end, 2};

% =========================
% INITIAL DATA & STATE
% =========================
basal_profile = basal_profile(:)';
historyStack = {};
maxHistory = 20;

dragging = false; dragIndex = 1;
% Target activity dots: 30-min resolution (48 points/day). The optimizer's
% decision variable (basal_profile) stays hourly (24 values) - these are
% independent resolutions; only the draggable target curve got finer.
%
% ROOT CAUSE of the reported lag: t_full used to be linspace(0,23,1440),
% squeezing 1440 one-minute samples into a 0-23 span instead of a true
% 24h day (0 to 23+59/60). At 1-hour resolution that ~4% compression was
% imperceptible (integer-hour labels look right either way). At 30-min
% resolution the bin size is itself only ~4% smaller than assumed, so the
% same compression now accumulates to nearly a FULL grid cell (~30min) of
% drift by the end of the day - that's what was actually seen as "lag".
% Fixed at the source: t_full now spans a genuine 24h day, minute-exact,
% and the 48 target points sit at true half-hour clock marks.
t_full = (0:1439) / 60;           % exact minute-of-day, 0 to 23+59/60
t_points = (0:47) / 2;            % exact half-hour marks, 0 to 23.5

% Per-patient absorption speed knob, mirroring AndroidAPS's
% DoubleKey.InsulinTrafficJamSpeedMultiplier (range 0.2-5.0, default 1.0):
% a direct multiplier on the depot's rate, the absorption from the site.
% Plasma and effect are the body's and stay as they are - see
% basal_iob_internal.
speedFactor_init = 1.0;

% Dose Interaction knob, mirroring AndroidAPS's DoubleKey.InsulinTrafficJamMixing
% (range 0-1, default 1): the share of every minute of basal that absorbs
% together with all insulin at the site, vs. on its own isolated curve. In
% the current model doses slow each other only while more than 5.1 U waits
% in the depot, which basal alone reaches only above about 20 U/h times the
% absorption speed, so for a real basal profile this knob changes nothing; it
% is kept so the tool mirrors the app.
mixFactor_init = 1.0;

% CGM lag knob, mirroring AndroidAPS's DoubleKey.InsulinTrafficJamCgmLag
% (range 0-30 min, default 8): one more first-order stage after the effect
% stage, so the activity curve is insulin's effect as the CGM sees it. See
% basal_iob_internal.
lagMinutes_init = 8;

[~, y_full_init] = basal_iob_internal(basal_profile, speedFactor_init, mixFactor_init, lagMinutes_init);
y_static = y_full_init(:)';
% Exact indices (no rounding needed): true half-hour mark k*30min is
% always exactly minute k*30 of the day, i.e. 1-based index k*30+1.
y_target_points = y_full_init((0:47)*30 + 1);
y_target_points_init = y_target_points;  % snapshot for the "has anything moved" check below

% =========================
% FIGURE & UI
% =========================
fig = uifigure('Name','Precision Activity Optimizer','Position',[100 100 1250 600]);
% Axes narrowed (was 880 wide) to make room for the Activity table on the
% right, mirroring the Basal table's 260px slot on the left.
ax = uiaxes(fig,'Position',[320 160 610 390]);
hold(ax,'on');

% --- THE PRECISION GRID ---
ax.XLim = [0 24];  % t_full now genuinely reaches 23:59, not just 23:00
ax.XTick = 0:23;
ax.XGrid = 'on';

% Activity (U/hr) runs on a much finer scale than IOB - basal rates are
% typically well under a few U/hr, and steady-state activity converges to
% the local basal rate exactly (mass conservation), so ticks are set tighter
% than the old IOB grid to keep small, meaningful differences visible.
% 1. Set Major Ticks every 0.1 for the primary lines
ax.YAxis.TickValues = 0:0.1:5;
ax.YGrid = 'on';
ax.GridColor = [0.6 0.6 0.6]; % Slightly darker for 0.1 lines
ax.GridAlpha = 0.4;

% 2. Set Minor Ticks every 0.02 for the micro lines
ax.YMinorGrid = 'on';
ax.MinorGridLineStyle = ':';
ax.MinorGridColor = [0.8 0.8 0.8]; % Lighter for 0.02 lines
ax.MinorGridAlpha = 0.6;
ax.YAxis.MinorTickValues = 0:0.02:5;

ax.YLabel.String = 'Activity (U/hr)';
ax.XLabel.String = 'Time of Day (Hours)';

tbl = uitable(fig,'Data',basal_profile',...
    'ColumnName',{'Basal'},'RowName',compose('%02d:00',0:23),...
    'Position',[20 160 260 390]);

% Mirrors the Basal table, but at the target curve's own 30-min resolution
% (48 rows) and showing y_target_points directly - i.e. exactly the values
% the cyan dots are currently sitting at, not the hourly optimizer output.
actRowNames = arrayfun(@(h,m) sprintf('%02d:%02d',h,m), ...
    floor((0:47)/2), mod(0:47,2)*30, 'UniformOutput', false);
actTbl = uitable(fig,'Data',y_target_points',...
    'ColumnName',{'Activity'},'RowName',actRowNames,...
    'ColumnEditable',true,'CellEditCallback',@onActivityEdit,...
    'Position',[970 160 260 390]);

uilabel(fig,'Text','Local Smoothing:','Position', [320 45 120 22]);
sld = uislider(fig, 'Position', [440 55 300 3], 'Limits', [0 1], 'Value', 0.2);

% Same range/default as the AndroidAPS preference (DoubleKey.InsulinTrafficJamSpeedMultiplier).
% 2.0 = the site absorbs twice as fast as standard; 0.5 = half as fast; plasma and
% effect stay as they are. Live callback so the gray "Original Activity" curve
% reshapes immediately as you drag it, same as the rest of this tool's
% directly-manipulable controls.
uilabel(fig,'Text','Absorption Speed:','Position', [320 85 120 22]);
sldSpeed = uislider(fig, 'Position', [440 95 300 3], 'Limits', [0.2 5.0], 'Value', speedFactor_init, ...
    'ValueChangedFcn', @(~,~) updateSpeedPlot());

% Same range/default as the AndroidAPS preference (DoubleKey.InsulinTrafficJamMixing).
% 1 = every dose absorbs together (the default); 0 = every minute of basal absorbs
% on its own. In the current model it matters only above 5.1 U in the depot.
uilabel(fig,'Text','Dose Interaction:','Position', [320 125 120 22]);
sldMix = uislider(fig, 'Position', [440 135 300 3], 'Limits', [0.0 1.0], 'Value', mixFactor_init, ...
    'ValueChangedFcn', @(~,~) updateSpeedPlot());

% Same range/default as the AndroidAPS preference (DoubleKey.InsulinTrafficJamCgmLag).
% 0 = no lag stage; 8 (the app's default) = the activity curve as a CGM running
% about 8 minutes behind the blood sees it. Not scaled by Absorption Speed:
% the lag belongs to the sensor, not the insulin. In the free space right of the
% other sliders, below the Activity table.
uilabel(fig,'Text','CGM Lag (min):','Position', [780 125 110 22]);
sldLag = uislider(fig, 'Position', [890 135 300 3], 'Limits', [0 30], 'Value', lagMinutes_init, ...
    'ValueChangedFcn', @(~,~) updateSpeedPlot());

hStaticLine = plot(ax, t_full, y_static, 'Color', [0.8 0.8 0.8], 'LineWidth', 1.2);
hTargetLine = plot(ax, t_full, interp1(t_points, y_target_points, t_full, 'pchip'), ...
              'b--', 'LineWidth', 1, 'Color', [0 0 1 0.4]);
hOptimized  = plot(ax, t_full, nan(size(t_full)), 'r', 'LineWidth', 2.5);
hPoints     = plot(ax, t_points, y_target_points, 'o', 'MarkerFaceColor', 'c', ...
              'MarkerSize', 8, 'ButtonDownFcn', @startDrag);

legend(ax, {'Original Activity', 'Target Activity', 'Optimized Activity', 'Dots'}, 'Location', 'northwest');

% BUTTONS
uibutton(fig,'Text','Optimize','Position',[20 50 85 30], 'ButtonPushedFcn',@(~,~) runOptimization());
uibutton(fig,'Text','Undo','Position',[110 50 85 30], 'ButtonPushedFcn',@(~,~) popHistory());
uibutton(fig,'Text','Save CSV','Position',[200 50 85 30], 'ButtonPushedFcn',@(~,~) saveToCSV());

fig.WindowButtonMotionFcn = @draggingFcn;
fig.WindowButtonUpFcn     = @stopDrag;

% -------------------------
% LOGIC FUNCTIONS
% -------------------------
function saveToCSV()
    [file, path] = uiputfile('basal_profile.csv', 'Save Basal Profile');
    if isequal(file,0), return; end
    T = table((0:23)', basal_profile', 'VariableNames', {'Hour', 'Basal_Rate'});
    writetable(T, fullfile(path, file));
    uialert(fig, ['Saved to ', file], 'Success', 'Icon', 'success');
end

function pushHistory(state)
    historyStack{end+1} = state(:)';
    if numel(historyStack) > maxHistory, historyStack(1) = []; end
end

function popHistory()
    if isempty(historyStack), return; end
    y_target_points = historyStack{end};
    historyStack(end) = [];
    updatePlots();
end

function startDrag(~,~)
    pushHistory(y_target_points);
    cp = ax.CurrentPoint;
    [~,dragIndex] = min(abs(t_points - cp(1,1)));
    dragging = true;
end

function draggingFcn(~,~)
    if ~dragging, return; end
    cp = ax.CurrentPoint;
    y_target_points(dragIndex) = max(0, cp(1,2));
    updatePlots();
end

function stopDrag(~, ~), dragging = false; end

function onActivityEdit(~, event)
    newVal = event.NewData;
    if ~isscalar(newVal) || ~isnumeric(newVal) || isnan(newVal)
        actTbl.Data(event.Indices(1), event.Indices(2)) = event.PreviousData;
        return;
    end
    pushHistory(y_target_points);
    y_target_points(event.Indices(1)) = max(0, newVal);
    updatePlots();
end

function updatePlots()
    y_interp = interp1(t_points, y_target_points, t_full, 'pchip');
    set(hTargetLine, 'YData', y_interp);
    set(hPoints, 'YData', y_target_points);
    actTbl.Data = y_target_points';
end

function updateSpeedPlot()
    % Reshapes the gray "Original Activity" reference curve to show how the
    % CURRENT basal_profile's activity looks at the newly-selected absorption
    % speed/dose interaction/CGM lag - lets you see any knob's effect before
    % touching any target dots or running the optimizer.
    [~, y_full_speed] = basal_iob_internal(basal_profile, sldSpeed.Value, sldMix.Value, sldLag.Value);
    set(hStaticLine, 'YData', y_full_speed);
end

function runOptimization()
    set(fig, 'Pointer', 'watch');
    drawnow;
    try
        y_target_full = interp1(t_points, y_target_points, t_full, 'pchip')';
        % Was compared against basal_profile directly, which only worked by
        % coincidence when both were 24-long (hourly activity happens to sit
        % close to the local basal rate). Now that the target grid is 48
        % points, compare against the target curve's OWN starting values
        % instead - dimension-safe, and the actually-correct check anyway
        % ("has any dot moved from where it started").
        [max_diff, move_idx] = max(abs(y_target_points(:) - y_target_points_init(:)));

        if max_diff < 0.001
            uialert(fig, 'Move a dot first.', 'Notice');
        else
            t_vec = 1:24;
            sigma = 1.5;
            smooth_mask = exp(-(t_vec - move_idx).^2 / (2 * sigma^2))';
            trans_mask = (smooth_mask(1:end-1) + smooth_mask(2:end)) / 2;
            x0 = basal_profile(:);
            s_val = sld.Value;
            speed_val = sldSpeed.Value;
            mix_val = sldMix.Value;
            lag_val = sldLag.Value;


%                 obj_fn = @(b) [ (activity_of(b')' - y_target_full(:)); ...
%                                 (s_val * 40 * (diff(b(:)) .* trans_mask(:))); ...

%                                 (0.5 * (b(:) - basal_profile(:))) ];

            % NOTE: this smoothing weight (40) was originally tuned against IOB-scale
            % residuals; activity runs on a different, generally smaller scale, so the
            % Local Smoothing slider may need retuning by eye against the new curve.
            obj_fn = @(b) [ (activity_of(b', speed_val, mix_val, lag_val)' - y_target_full(:)); ...
            (s_val * 40 * diff(b(:))) ];
            options = optimoptions('lsqnonlin','Display','none','MaxIterations',50);
            [basal_opt, ~] = lsqnonlin(obj_fn, x0, zeros(24,1), 20*ones(24,1), options);

            basal_profile = round(basal_opt(:)', 2);
            tbl.Data = basal_profile';
            [~, act_opt] = basal_iob_internal(basal_profile, speed_val, mix_val, lag_val);
            set(hOptimized, 'YData', act_opt);
        end
    catch ME
        uialert(fig, ME.message, 'Error');
    end
    set(fig, 'Pointer', 'arrow');
end

end

% -------------------------
% TRAFFIC JAM IOB ENGINE (the current AndroidAPS model)
% -------------------------
function [iob, act] = basal_iob_internal(hourly_profile, speedFactor, mixFactor, lagMinutes)
    if nargin < 2, speedFactor = 1.0; end
    if nargin < 3, mixFactor = 1.0; end
    if nargin < 4, lagMinutes = 8.0; end
    basal_1min = repelem(hourly_profile(:)', 60) / 60.0;
    minutes_in_day = 1440;

    % The Traffic Jam model of AndroidAPS's Pool Compartment fork, as on its
    % branch micro-dose-boluses (plugins/insulin/.../tsunami/TrafficJamChain.kt
    % and TsunamiIobEngineImpl.kt; README, "How it works" and "Absorption rates
    % and the fit"). Every minute's basal lands in the depot D, under the skin;
    % from there it is absorbed into the blood X, which drives the effect stage
    % A and, with a CGM lag, the stage C the CGM has yet to show:
    %   D -(k1)-> X -(k_plasma)-> A -(k_effect)-> C -(kc)-> out
    % Activity is the rate leaving the last stage (k_effect*A, or kc*C with a
    % CGM lag), in U/h here; IOB is D + X + A + C. At steady state activity
    % equals the basal rate (mass conservation).
    %
    % The depot: k1 = speed * min(K1_B0 * D^K1_B1, K1_MAX), D the insulin in
    % the depot in U. While it holds less than 5.1 U it empties at its top
    % rate (half-life 10.4 min), however much it holds; above that, the more
    % it holds the slower (crowding). Fitted, with the plasma half-life, to
    % serum insulin lispro from two pump studies of Lyumjev (the EMA report's
    % study ITSC and Leohr et al. 2024). The rate is re-evaluated at every
    % minute from the depot just after that minute's basal and held through
    % the next minute, as the engine does.
    K1_B0 = 0.16845118;   % crowded depot rate K1_B0 * D^K1_B1, 1/min (settled site, speed 1)
    K1_B1 = -0.56700878;  % crowding exponent
    K1_MAX = 0.06670178;  % top depot rate, 1/min: half-life 10.4 min below 5.1 U
    % Plasma (half-life 49.6 min) and effect (2.5 min, fitted from measured
    % serum insulin to blood glucose) are the body's and drain at fixed rates
    % that nothing changes, not even the speed setting.
    k_plasma = log(2) / 49.6;
    k_effect = log(2) / 2.5;

    % Per-patient absorption speed (DoubleKey.InsulinTrafficJamSpeedMultiplier):
    % multiplies the depot's rate only - absorption from the site - so 2.0
    % makes the site absorb twice as fast without halving a dose's action time.
    % A settled site: the app's New Site Speed and Ramp slow a new site over
    % its first 48 hours, and a basal profile is for settled sites.
    depotRate = @(D) speedFactor * min(K1_B0 * max(D, 1e-6)^K1_B1, K1_MAX);

    % CGM lag (DoubleKey.InsulinTrafficJamCgmLag, 0-30 min, default 8): one
    % more first-order stage, dC/dt = k_effect*A - kc*C with kc = 1/lagMinutes,
    % so the activity is insulin's effect as the CGM sees it, and C, effect
    % that has happened in the blood but not yet on the CGM, counts as insulin
    % on board. A dose's total effect is unchanged, only its timing moves (a
    % lone 1 U bolus peaks at 34 min with no lag, 40 with 5, 45 with 8, 50 with
    % 12). Not scaled by the speed: the lag belongs to the sensor.
    if lagMinutes > 0
        kc = 1.0 / lagMinutes;
        k_out = kc;
    else
        kc = 0.0;
        k_out = k_effect;
    end
    n_stages = 3 + (kc > 0);  % D, X, A, and C with a CGM lag

    % Dose interaction (DoubleKey.InsulinTrafficJamMixing, 0-1, default 1): every
    % minute's basal splits into a SHARED branch, mixFactor * the dose, which
    % absorbs with all insulin at the site (the pooled run below, at the depot's
    % whole mass), and an INDIVIDUAL branch, (1 - mixFactor) * the dose, which
    % absorbs as a dose of its own full size with no knowledge of any other:
    %   result = mixFactor * pooled + (1 - mixFactor) * (sum of isolated curves).
    % Below 5.1 U the depot rate doesn't depend on the mass, so both branches
    % follow the same curve and the knob changes nothing; basal alone stays
    % below 5.1 U up to about 20 U/h times the speed.

    % ---------------------------------------------------------------
    % SHARED (pooled) branch: all basal in one depot.
    % ---------------------------------------------------------------
    % EXACT 24-HOUR WARMUP: Ensures t=1441 perfectly aligns with 00:00 of the next day
    warmup_mins = 1440;

    % 48 hours total (24h warmup + 24h recording)
    full_sim_profile = repmat(basal_1min, 1, 2);
    full_timeline_len = warmup_mins + minutes_in_day;

    iob_pooled = zeros(1, minutes_in_day);
    act_pooled = zeros(1, minutes_in_day);

    s = zeros(n_stages, 1);      % [D; X; A] or [D; X; A; C]
    k1 = depotRate(0);           % empty depot: the top rate
    Phi = stepMatrix(k1, k_plasma, k_effect, kc);
    for t = 1:full_timeline_len
        % 1. One minute at the depot rate held since the previous minute.
        s = Phi * s;
        % 2. This minute's basal lands in the depot at its end, as the engine
        % delivers rate/60 U at the end of every minute.
        s(1) = s(1) + full_sim_profile(t);
        % 3. Re-evaluate the depot rate from the depot's new mass. It changes,
        % and the step matrix with it, only above 5.1 U.
        k1_new = depotRate(s(1));
        if k1_new ~= k1
            k1 = k1_new;
            Phi = stepMatrix(k1, k_plasma, k_effect, kc);
        end
        % 4. Record after warmup. Scaled by 60 to U/hr, same convention as the
        % rest of this tool's activity curves.
        if t > warmup_mins
            record_idx = t - warmup_mins;
            iob_pooled(record_idx) = sum(s);
            act_pooled(record_idx) = k_out * s(end) * 60.0;
        end
    end

    if mixFactor >= 1.0
        iob = iob_pooled;
        act = act_pooled;
        return;
    end

    % ---------------------------------------------------------------
    % INDIVIDUAL (unpooled) branch: only built when mixFactor < 1. Every
    % minute's basal is its own dose, followed for 24 hours like the pooled
    % branch, so at steady state activity equals the basal rate at any dose
    % interaction. (The engine drops a dose after 480 minutes, when 0.2% of it
    % is left, in both branches alike; cutting only this one would make the
    % knob shift the curve by that much.)
    % Doses with the same hourly rate share one isolated curve, time-shifted,
    % so one curve per distinct rate is summed over its minutes by a linear
    % convolution - identical to summing every minute's dose directly.
    % ---------------------------------------------------------------
    LOOKBACK = warmup_mins;

    iob_indiv_full = zeros(1, full_timeline_len);
    act_indiv_full = zeros(1, full_timeline_len);

    distinct_rates = unique(hourly_profile(hourly_profile > 0));
    for r = distinct_rates(:)'
        amt = r / 60.0;  % U delivered in exactly one minute at this hourly rate

        % This amount's own isolated curve, its depot rate re-evaluated every
        % minute from its OWN (shrinking) depot mass; elapsed 0..LOOKBACK min.
        g = zeros(n_stages, LOOKBACK + 1);
        g(1, 1) = amt;
        gk1 = depotRate(amt);
        gPhi = stepMatrix(gk1, k_plasma, k_effect, kc);
        for i = 2:(LOOKBACK + 1)
            g(:, i) = gPhi * g(:, i - 1);
            gk1_new = depotRate(g(1, i));
            if gk1_new ~= gk1
                gk1 = gk1_new;
                gPhi = stepMatrix(gk1, k_plasma, k_effect, kc);
            end
        end
        g_iob = sum(g, 1);                  % IOB kernel, elapsed 0..LOOKBACK
        g_act = k_out * g(end, :) * 60.0;   % activity kernel (U/hr), as the CGM sees it with a lag

        % Mask: 1 at every minute this rate is actually delivered, 0 elsewhere.
        % Plain indicator, NOT amt - g_iob/g_act are already the full curve for
        % a dose of exactly this amount.
        mask = zeros(1, full_timeline_len);
        mask(full_sim_profile == amt) = 1;
        if ~any(mask)
            continue;
        end

        % conv(mask, kernel)(t) = sum_{k=1}^{len(kernel)} kernel(k)*mask(t-k+1):
        % at minute t, this rate's doses from the trailing LOOKBACK minutes,
        % each at its own elapsed time.
        conv_iob = conv(mask, g_iob);
        conv_act = conv(mask, g_act);
        iob_indiv_full = iob_indiv_full + conv_iob(1:full_timeline_len);
        act_indiv_full = act_indiv_full + conv_act(1:full_timeline_len);
    end

    iob_individual = iob_indiv_full(warmup_mins+1 : warmup_mins+minutes_in_day);
    act_individual = act_indiv_full(warmup_mins+1 : warmup_mins+minutes_in_day);

    iob = mixFactor * iob_pooled + (1 - mixFactor) * iob_individual;
    act = mixFactor * act_pooled + (1 - mixFactor) * act_individual;
end

% Anonymous functions can't discard basal_iob_internal's first output inline;
% this just exposes activity alone for the optimizer's objective function.
function act = activity_of(hourly_profile, speedFactor, mixFactor, lagMinutes)
    if nargin < 2, speedFactor = 1.0; end
    if nargin < 3, mixFactor = 1.0; end
    if nargin < 4, lagMinutes = 8.0; end
    [~, act] = basal_iob_internal(hourly_profile, speedFactor, mixFactor, lagMinutes);
end

function Phi = stepMatrix(k1, k_plasma, k_effect, kc)
    % One minute of the chain D -(k1)-> X -(k_plasma)-> A -(k_effect)-> C -(kc)->
    % out at constant rates: the matrix exponential of its rate matrix, exact
    % for any rates, coinciding ones included (the depot rate crosses the
    % others as the speed changes, and a 3.6-minute lag would put the CGM rate
    % on the effect rate). AndroidAPS's TrafficJamChain.propagate computes the
    % same step in closed form. Without a CGM lag (kc = 0) the chain stops at A.
    if kc > 0
        M = [-k1, 0, 0, 0; k1, -k_plasma, 0, 0; 0, k_plasma, -k_effect, 0; 0, 0, k_effect, -kc];
    else
        M = [-k1, 0, 0; k1, -k_plasma, 0; 0, k_plasma, -k_effect];
    end
    Phi = expm(M);
end
