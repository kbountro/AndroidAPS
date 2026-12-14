# Lyumjev Compartment Model

This is the "Lyumjev Compartment Model" insulin plugin (formerly "Lyumjev U100 (Tsunami Traffic Jam)"), built around one idea: insulin sitting under the skin doesn't all absorb at the same fixed speed. The more of it there is, the slower it is absorbed, and a new dose slows the absorption of all insulin still waiting, not just its own. Fitted to serum insulin from two pump studies, that happens while more than about 5U in all waits under the skin: below that the site absorbs at one top speed however much it holds, so doses slow each other only when together they keep more than 5U there. A large bolus does; SMBs and basal on their own rarely add up to that much.

There's another implementation of this idea on branch `AAPS_dev_TsunamiMods` (one curve
per dose, rather than the shared tanks below) — see its own README. The present method tackles the problem of activity curve's discontinuity: here activity never jumps, neither when a dose is given nor when the rates are re-evaluated (see below).

The model is inspired by piecycle's Tsunami PD model (https://github.com/piecycle/tsunami), which adapts the absorption rate based solely on the individual dose. This branch started as an expansion of that model, but the target curve itself has since changed: the absorption constants are fitted to serum insulin from two pump studies, not to clamp activity curves, and the effect stage comes from a study that measured serum insulin and blood glucose together after correction boluses (see "Absorption rates and the fit"). On a settled pump site the depot's half-life is 10.4 minutes with up to 5U in it, so most of a dose's timing comes from its time in the blood (half-life 49.6 minutes); the delay to its effect is short (2.5 minutes), and crowding acts only while more than 5U waits at the site, adding minutes. A lone 1U bolus's activity peaks at 45 minutes with the default 8-minute CGM lag (34 without), and 1 - IOB/dose reaches 0.9 after 194 minutes (186 without).

This fork also replaces AutoISF's step-based activity detection with a physiological activity curve,
and the basal it takes off during and after activity is not given back when it fades: see
[The activity curve](#the-activity-curve) and
[Basal held back is not given back](#basal-held-back-is-not-given-back).

## How it works

Every dose (bolus, extended bolus, temp basal delivery) moves through three stages: the **depot**
(under the skin at the infusion site, not yet absorbed), **plasma** (insulin in the blood) and
**effect** (insulin effect still to come), and with a CGM lag set (the default) a fourth, the effect
the CGM has yet to show. A dose adds straight into the depot and moves down the chain; a bolus or
SMB enters as the pump gives it, in small pulses (see "Micro-doses"). Reported IOB is whatever's
left across all stages; reported activity is the rate at which the last stage empties.

Only the depot crowds: above about 5U, the more insulin sits in it, the slower it empties. Plasma
(half-life 49.6 minutes) and effect (half-life 2.5 minutes) are the body's and drain at fixed rates
that nothing changes, not even the speed setting. The depot's rate is re-evaluated at every whole
minute and right after every bolus (at the bolus's site), from the insulin then in the depot, and held
in between. Boluses, SMBs, extended boluses and delivered basal (the profile rate, temp basals and
zero temps alike) crowd each other once the depot holds more than that: a large bolus slows every
earlier dose still in the depot, and the insulin already there slows the bolus. Crowding stays within
one infusion site: insulin given before a cannula/site change never crowds insulin given after it. How
strongly doses crowd each other is a setting, the dose interaction (see "Dose interaction" below); at
its default of 1 they all share one rate, as described here. With the fitted constants (below) the
depot's rate on a settled site is 0.0667 per minute (half-life 10.4 minutes) with anything up to 5.1U
in the depot, 0.0457 with 10U (15.2 minutes) and 0.0308 with 20U (22.5 minutes). The 5U is all the
insulin in the depot together, however many doses it came from, but the depot empties fast enough that
SMBs and basal alone seldom get there: the 12-SMB cascade further below holds at most 2.1U, and
keeping 5U in the depot takes more than about 20 U/h for a while on a settled site (6 U/h on a new
one). Below it they absorb at the top rate and slow nothing.

A new infusion site absorbs more slowly: at the new-site speed (0.31 by default) right after the
change, rising to full speed over the new-site ramp, 48 hours by default (see "Site age" below).

A new dose goes into the depot, and the depot's rate is re-evaluated right after it with the dose
included, so from then on, above 5U, it slows insulin still in the depot. The dose adds nothing to the
later stages, whose rates are fixed, so the reported activity never jumps, neither when a dose is
given nor when the depot's rate is re-evaluated. Nor does a dose ever lower it: whatever it slows,
more leaves the depot at every later moment than without it (8U, then 4U a quarter of an hour later,
never gives less activity than the 8U alone; Python replica of the engine).

Profile basal (the true baseline, evaluated as if nothing else was happening) is tracked independently as usual, with a profile switch's percentage only while it is in force (see [Profile percentages and the profile baseline](#profile-percentages-and-the-profile-baseline)), following the same mechanism among its own doses only: each minute of profile basal interacts with the rest of the profile basal by the dose interaction value (see below), never with delivered insulin, so with no temp basal, no change of percentage and no other insulin running it evolves identically to delivered basal, and it is the same every day for the same profile. The IOB the loop uses (bolus IOB + net basal IOB) is total IOB minus profile basal IOB, where total IOB is all insulin on board at the site (boluses, SMBs, extended boluses and delivered basal), computed every minute as above. Above a dose interaction of 0, boluses, SMBs and extended boluses that take the depot above 5U also slow the delivered basal; the basal they hold back is part of total IOB, and AAPS shows it under net basal IOB even with no temp running. The zero-temp IOB used for the zero-temp prediction is the same difference from a run with delivered basal stopped one minute from now, IOB and activity both.

## Absorption rates and the fit

The depot's rate law and the plasma stage are fitted to serum insulin lispro after pump boluses of
Lyumjev in two studies, all six curves together, each study's mean curves digitized from its figures:

- the pump study in the EMA's Lyumjev assessment report (EMA/86760/2020, study ITSC, figures 17 and
  18): a breakfast bolus on a MiniMed 640G with the basal running, on day 1 and day 3 of one 3-day
  infusion set, as a single-wave bolus (1.5 U/min) and a dual-wave one (half at 1.5 U/min, half over
  3 hours);
- Leohr et al. (Diabetes Obes Metab 2024;26:215), the Lyumjev arm, on MiniMed 640G pumps: a 7.4U
  bolus (the paper's geometric mean), a rapid single wave (15 U/min, per the trial's protocol), with
  the basal running on day 1 of a treatment period, and the fall of serum insulin after the basal was
  suspended on day 2.

The pump's delivery is replayed as it was given: boluses in 0.05U pulses, a minute of pulses at a
time, and the basal and the square wave a dose a minute, all of it in one depot (dose interaction 1,
as insulin from one cannula pools). Serum is taken as proportional to the plasma stage, with one scale
per study. The doses the reports leave out are worked out from the reports' own numbers:

- ITSC's bolus, 9.8U: its serum area above the pre-dose level against the serum area per unit of study
  ITRR in the same report (15U in younger adults with type 1 diabetes: 90.4 pmol·h/L per U; the four
  curves give 9.6-10.1U);
- ITSC's basal, 0.62 U/h: its pre-dose serum (52-59 pmol/L) against the same area per unit;
- Leohr's basal, 0.58 U/h: the pre-bolus serum (45.8 pmol/L) against the bolus's area above it, which
  the paper reports (589 pmol·h/L for the 7.4U); the Humalog arm, the same patients on the same basal
  rates, gives the same.

Leohr plots the suspension only as the change from a level it doesn't give (it falls 50 pmol/L in 3
hours, more than the 46 pmol/L the basal held before day 1's bolus), so the suspension counts by its
shape, its starting level fitted.

The sites' ages come from the two trials' protocols (ITSC NCT03056456, Leohr NCT04276207): each
infusion set went in the evening before day 1, so ITSC's day-1 bolus came about 12 hours after
insertion and its day-3 bolus about 60, Leohr's bolus about 15 hours after and its suspension about
33.5. One start speed at insertion, rising linearly to full speed over the 48-hour ramp, gives each
curve its site's speed. Neither study measured a site younger than 12 hours, so a site's first hours
are the ramp's straight line drawn back.

Fitted (masses in U, rates per minute, a settled site at speed 1): the depot's rate is
min(0.16845118 * D^-0.56700878, 0.06670178), D the depot mass: 0.0667 per minute (half-life 10.4
minutes) while the depot holds less than 5.1U, slower above. The plasma half-life is 49.6 minutes and
the start speed 0.31: 0.48 by ITSC's day-1 bolus, 0.53 by Leohr's, full speed by ITSC's day 3.
Fitting the ramp as well, or each study's day-1 speed on its own, fits hardly better. The previous
constants, a power law with no cap fitted to ITSC alone with a 10U bolus assumed (R^2 there 0.993 /
0.986 on day 1, 0.983 / 0.972 on day 3), fit the six curves worse (only the scales and the start
speed fitted), and so does that power law refitted to them:

| Fitted to the six curves | Weighted error | ITSC single wave, day 1 / day 3 | ITSC dual wave, day 1 / day 3 | Leohr bolus | Leohr suspension |
|---|---|---|---|---|---|
| Capped, start 0.31, 48-hour ramp (the model) | 0.0051 | 0.993 / 0.984 | 0.989 / 0.972 | 0.991 | 0.984 |
| Capped, the ramp fitted too: 60 hours from 0.35 | 0.0050 | 0.993 / 0.984 | 0.990 / 0.972 | 0.991 | 0.986 |
| Capped, each study's day 1 at its own speed (ITSC 0.48, Leohr 0.55) | 0.0050 | 0.993 / 0.985 | 0.989 / 0.972 | 0.992 | 0.985 |
| Power law, no cap, refitted: 0.0691 * D^-0.067, plasma 49.3 | 0.0061 | 0.992 / 0.980 | 0.984 / 0.970 | 0.992 | 0.979 |
| Previous constants: 0.11391363 * D^-0.32231826, plasma 51.5 | 0.0084 | 0.994 / 0.982 | 0.987 / 0.978 | 0.985 | 0.924 |

The weighted error sums each curve's squared residuals over its range; the other columns are R^2. The
fitted ramp ends exactly at ITSC's day-3 bolus, the longest ramp that leaves that site at full speed,
so these curves don't pin the ramp down; the model keeps 48 hours. With the two basal rates fitted
instead of worked out, the capped law picks 0.65 and 0.61 U/h and still fits best (0.0051, against
0.0060 for the refitted power law). The capped law's first fit, before the site ages and with Leohr's
bolus replayed at 1.5 U/min, was min(0.16463769 * D^-0.54393754, 0.06827318) with a plasma half-life
of 50.9 minutes and day 1 taken as the site change (start 0.48). On the month's meal-free nights
(below) the model, the refitted power law and the previous constants explain glucose about equally
well at the default settings, so the choice rests on the serum curves.

The effect stage is the delay from insulin in the blood to its effect on blood glucose: the same for
every insulin lispro product and every route once the insulin is in the blood. It is fitted from
measured serum insulin lispro to measured plasma glucose, with no glucose clamp, after the correction
boluses of Leohr et al. (Diabetes Obes Metab 2024;26:215): 32 adults with type 1 diabetes on MiniMed
640G pumps had their basal suspended until plasma glucose reached 240 mg/dL, then got 0.2 U/kg of
Lyumjev or Humalog by injection (crossover). Plasma glucose was measured every 5 minutes, serum insulin
lispro every 5 minutes for the first hour and less often up to 5 hours. Glucose was still rising, about
1 mg/dL per minute, when the bolus was given. The fit lets that rise continue at a constant rate and
the insulin, one first-order stage from the measured serum, bend it down, each arm with its own start,
rise and scale (mean curves digitized from the paper's figures):

| Fit | Effect half-life | R^2 | R^2 at 8 / 20 minutes |
|---|---|---|---|
| Lyumjev and Humalog, one half-life | 2.5 min (about 1.5-3.5) | 0.9985 | 0.996 / 0.990 |
| Lyumjev alone | 1.5 min | 0.9994 | 0.997 / 0.992 |
| Humalog alone | 3 min | 0.998 | 0.996 / 0.989 |
| Each, from 20 or 30 minutes after the bolus only | 3.5-8 min | | |
| Each, the rise changing linearly, or glucose shifted 2.5 minutes either way | 0-5 min | | |

Glucose turned down 10 minutes after the Lyumjev injection and 15-20 minutes after the Humalog one; a
stage of 20 minutes or more cannot stop the rise that soon. The model uses 2.5 minutes. The same
paper's basal suspension, where glucose rises as serum insulin falls, fits anything from 1 to 40
minutes, and a clamp study of pump basal steps (Heinemann et al., Diabetes Care 2009;32:1437) fits 8,
20 and 30 minutes equally well: basal changes are too slow to time a stage this short.

Glucose clamps come out slower. Fitted the same way from measured serum to the clamp's glucose infusion
rate (no absorption model), as one first-order stage, the clamp studies give 20-40 minutes:

| Study (source) | People | Insulin, dose | Effect half-life | R^2 | R^2 at 8 minutes |
|---|---|---|---|---|---|
| ITRR (Linnebjerg et al., Clin Pharmacokinet 2020) | type 1, younger adults | Lyumjev, 15U | 23.5 min | 0.986 | 0.87 |
| ITRR | type 1, younger adults | Humalog, 15U | 30 min | 0.988 | 0.79 |
| PDY12704 (FDA review of Admelog) | type 1 adults | Humalog and Insulin lispro Sanofi, 0.3 U/kg | 27 min, saturating | 0.978 | 0.84 |
| ITRU (Leohr et al., Clin Pharmacokinet 2020) | type 2 | Lyumjev, 15U | 29 min | 0.983 | 0.85 |
| ITRU | type 2 | Humalog, 15U | 27.5 min | 0.979 | 0.84 |
| IOPY (EMA report on Humalog 200 U/mL) | healthy | Humalog, 20U | 39 min, saturating | 0.964 | 0.82 |

At the higher doses the infusion rate levels off at its peak, which a saturating link (Emax) allows for;
fitted as a straight line instead, those two studies give 37.5 and 54 minutes. The papers' curves are
smoothed (LOESS); smoothing the model's prediction the same way moves the fits by less than a minute.
Faster aspart and NovoRapid, fitted the same way from the EMA's report on Fiasp (adults with type 1
diabetes), give 29 and 30.5 minutes after injections and 29.5 and 23.5 minutes after a pump bolus on
top of the pump's basal. A clamp holds blood glucose at its target by infusing glucose, measured every
minute, so its infusion rate can trail the insulin's actual effect by a minute or two at most: each
minute of trailing would leave blood glucose some 3-4 mg/dL below target at peak action. Lilly's own
population PK/PD model, built on pump users and used for injections too, puts the lispro effect
compartment at 2.1 per hour (FDA review of Lyumjev's pediatric and pump use, 2022): a half-life of 19.8
minutes. Why the clamps come out slower is open: a type 1 clamp stops its IV insulin at dosing, and its
fading effect hides the first part of the new dose's; healthy subjects' own insulin falls as the dose
acts (they gave the slowest fits); and in a clamp the liver's glucose output is already suppressed,
while free glucose includes the liver's response. The loop predicts free glucose, not a clamp's
infusion rate.

The engine was also run over a month of real-world closed-loop pump and CGM data at each setting. On
the meal-free nights (windows from 03:00 to 06:30, at least 4 hours after a meal, each night's own
offset and drift removed, one free gain for the ISF scale), with the absorption law above and the
default 8-minute CGM lag, effect stages of 1 to 3 minutes did best, about equally, on the nights at
least a day after a site change (5 minutes a little worse, 20 clearly worse); with the previous
constants, 5 minutes did. With the previous constants, over the whole day, where meals overlap, a
score of the fast glucose fluctuations (each 30-minute window's glucose change and insulin effect
stripped of their moving average over +-1 to 3 hours) favoured 16-25 minutes, and a score of
unexplained glucose falls, which mostly reflects the basal profile and the curve's tail, favoured 8.

Other structures were tested earlier against the ITSC curves alone, and against the month on that
earlier score (with the 8-minute effect stage). A depot that absorbs part of
every dose without crowding fits the pump curves slightly better (R^2 0.993 / 0.986 / 0.985 / 0.980)
but explained the month less well than the fitted plasma stage. Two effect stages in parallel, a fast
and a slow one, fit all three clamp studies' infusion rates better than one stage (ITRR: R^2 0.987
against 0.982), with 20-28% of the effect in the fast stage; that split explained the month much
worse. A split fitted to the month itself (about 75% fast, the slow stage's half-life about 75
minutes) explained it better than one stage, but contradicts the clamp studies and adds two settings,
so the model keeps one depot and one effect stage.

Minutes until 1 - IOB/dose of a lone bolus reaches 0.5 / 0.9, and its activity peak (nothing else in
the system, no basal, absorption speed 1.0, a settled site, the default dose interaction of 1, the
bolus in 0.05U pulses at 1.5 U/min, whole curve). Up to 5U the doses differ only by the time the pump
takes to give them. The capped law's first fit gave 1U 79 / 198 and a peak at 44 with the default lag.
The last two columns are earlier versions': the previous constants (the power law before the cap, with
the 2.5-minute effect stage, the default CGM lag and the same pulses; with the 20-minute effect stage
before that, 1U gave 98 / 223 and a peak at 62, with the 8-minute one 80 / 199 and 45, and with the
plasma stage held at 44 minutes 75 / 177 and 47), and the clamp fit before those (crowded depot and
transit, a 5.3-minute active stage, fitted to the report's clamp activity curves; no CGM lag, the
bolus whole):

| Dose | No CGM lag | CGM lag 8 minutes (default) | Previous constants, lag 8 | Clamp fit |
|------|------------|-----------------------------|---------------------------|-----------|
| 0.1U | 70 / 185, peak 34 | 78 / 194, peak 44 | 67 / 187, peak 29 | 55 / 97 |
| 0.3U | 70 / 185, peak 34 | 78 / 194, peak 44 | 68 / 188, peak 30 | 68 / 121 |
| 1U   | 70 / 186, peak 34 | 78 / 194, peak 45 | 71 / 191, peak 34 | 86 / 155 |
| 3U   | 71 / 186, peak 35 | 79 / 195, peak 45 | 75 / 194, peak 39 | 108 / 195 |
| 5U   | 71 / 187, peak 36 | 80 / 195, peak 46 | 77 / 196, peak 43 | 120 / 217 |
| 10U  | 74 / 190, peak 39 | 83 / 198, peak 49 | 81 / 201, peak 49 | |
| 20U  | 82 / 198, peak 50 | 90 / 206, peak 59 | 88 / 208, peak 57 | |

The clamp fits used the clamp curves of 7, 15 and 30U injections, normalized to unit area. Those
curves come from healthy subjects, whose glucose infusion rate saturates (above), so the 30U curve
looked broad and slow, and the fits read that as crowding: small doses came out much faster than
large ones. Serum insulin shows much less dependence on the dose. Their constants, for reference:
depot and transit 0.01784168 * M^-0.2224188, active stage 0.1297809 (the last of them);
before that a crowded active stage (K1_B0 0.01617986, K1_B1 -0.03676295, KE_E0 0.0427785, KE_E1
-0.4966087), EPAR plus TsunamiMods' small-dose curves (0.017258, -0.215412, KE 0.4389397), the rate
held per dose (0.032072, -0.303093, KE 0.0315818; raw EPAR 0.044874, -0.339993, KE 0.0170232), and a
depot-only version (0.069092 * M^-0.596593, K2 0.031796, KE ln(2)/44).

The engine drops a dose 480 minutes after it is given. With the default 8-minute CGM lag, 0.18% of a
1U bolus and 0.24% of 30U are still on board by then at speed 1 on a settled site; 0.25-0.81% at speed
0.5 or on a new site; 1.85-5.66% at speed 0.5 on a new site. At the lowest settings it matters most:
at speed 0.2 with a new-site speed of 0.2 (a depot half-life of over 4 hours), 27% of 1U and 56% of
30U.

The plots below were generated with the depot-only version's constants and have not been
regenerated yet.

![Pool Compartment vs TsunamiMods vs conventional Tsunami vs EPAR clamp data](traffic_jam_comparison.svg)

Single isolated doses, nothing else in the system: 2U (extrapolated, no EPAR reference)
and 7U/15U/30U at the actual EPAR calibration points, now alongside `AAPS_dev_TsunamiMods`'
own curve so the two forks can be compared directly, not just against conventional Tsunami
and the real data.

## Per-patient absorption speed

A preference (Insulin settings → Absorption Speed, New Site Speed and Ramp, Dose Interaction, CGM Lag, Pulse Size and Bolus Speed → Absorption Speed,
`DoubleKey.InsulinTrafficJamSpeedMultiplier`, range 0.2-5.0, default 1.0) multiplies the depot's
rate: the absorption from the site. Plasma and effect are the body's and stay as they are, so 2.0 makes
the site absorb twice as fast but doesn't halve a dose's whole action time. At 1.0 the site absorbs as
the pump study's did on day 3 of the infusion set. It's a direct multiplier applied as-is.

## Site age

A preference (Insulin settings → Absorption Speed, New Site Speed and Ramp, Dose Interaction, CGM Lag, Pulse Size and Bolus Speed → New Site Speed,
`DoubleKey.InsulinTrafficJamSiteStartSpeed`, range 0.2-1.0, default 0.31) sets how fast a new
infusion site absorbs, as a share of a settled site's speed. Right after a cannula/site change
(`TE.Type.CANNULA_CHANGE`) the site absorbs at this share of the absorption speed, rising linearly to
the full absorption speed over the new-site ramp. The default is the speed at insertion fitted to both
pump studies, whose sites were 12 to 60 hours old when measured (see "Absorption rates and the fit");
12 hours in, a site absorbs at 0.48. 1.0 turns it off.

Another preference (Insulin settings → Absorption Speed, New Site Speed and Ramp, Dose Interaction, CGM Lag, Pulse Size and Bolus Speed → New Site Ramp,
`DoubleKey.InsulinTrafficJamSiteRamp`, range 1-168 hours, default 48) sets the ramp: how many hours a
new site takes to reach the full absorption speed, how long the pump takes to settle the area. With 48
the pump studies fit about as well as with a fitted ramp, which ends at their oldest site (60 hours).

A bolus given right at a site change, with the defaults, no basal: 1U reaches 1 - IOB/dose of 0.5 /
0.9 after 111 / 243 minutes and peaks at 72 (24 hours after the change 87 / 204 and 53; settled 78 /
194 and 45); 3U 112 / 244 and 73 (87 / 205 and 53; settled 79 / 195 and 45).

Every site is independent of the others. Insulin given before a cannula/site change stays at the old
site: it never crowds insulin given after the change, nor is crowded by it, and keeps absorbing at the
old site's own speed (on the old site's own ramp, if that was still running); the ramp starts only
for the new site and only the insulin given to it. A bolus belongs to the site in use when it starts,
even if a site change is logged while its pulses are still being given. Between whole minutes only the
site given insulin has its rate re-evaluated, so one site's doses don't even change the steps in which
another site's insulin is computed: the insulin of the two sites is the sum of each alone, to
rounding (SiteChangeTest). Priming boluses, which fill the cannula or the tubing, are never insulin on board, as
in AAPS's own calculator, though they still count as the last bolus for the SMB interval.

The engine loads site changes from a week (the longest ramp) before the records it reads, so the age
of the site in use at the start of every window is known. Below a dose interaction of 1, a dose's
individual branch absorbs at its site's speed when the dose is given, its age factor rounded to 0.01
(a new site's ramp then needs about 50 isolated curves per amount, not one per minute). The insulin
plugin's own single-dose curve doesn't know the site and shows a settled one.

A month of closed-loop data was also checked for insulin that a site stops absorbing late in its life.
Slowing every site down from a fixed age (72 or 96 hours) fitted the glucose data worse (on the earlier
score of unexplained glucose falls, with the 8-minute effect stage), so the model
has no such rule; a failing site shows up as unexplained rises, which the loop's sensitivity detection
handles.

## Dose interaction

A second preference (Insulin settings → Absorption Speed, New Site Speed and Ramp, Dose Interaction, CGM
Lag, Pulse Size and Bolus Speed → Dose Interaction, `DoubleKey.InsulinTrafficJamMixing`, range 0-1,
default 1.0) sets the share of every dose that absorbs together with all insulin at the injection
site. Every delivery is one dose: each pulse of a bolus or SMB (see "Micro-doses"), and each
minute's delivered basal (profile rate, temp basals, zero temps and temps faked by extended
boluses), extended bolus and profile basal. Each dose is split into two branches, each a depot →
plasma → effect chain:

- a shared branch, value × the dose, absorbing with the shared branches of all other doses of its
  group (all delivered insulin, or, for the profile baseline, all profile basal). Its rate follows
  the group's whole depot mass as if all of that insulin were in the shared branches, so together
  they are value × the one shared pool fitted above.
- an individual branch, (1 - value) × the dose, absorbing on its own. Its rate follows its own depot
  mass as if the whole dose were in it, so it is (1 - value) × the dose's isolated curve, which
  depends on the amount and the site's speed and is computed once per amount and speed and kept in
  memory.

So every IOB and activity is value × its value at 1 plus (1 - value) × the doses' isolated curves
summed, and a dose with no other insulin on board follows the fitted curve at every value (a bolus of
more than 5U, being many pulses, does not). At 0 the feature is off: no dose interacts with any other,
each absorbs as an isolated dose of its own size (a minute of basal as a dose of rate/60 U, a pulse as
a dose of the pulse size), and a cascade is exactly the sum of its SMBs' pulses' isolated curves on
any basal rate. At 1 all insulin follows the same path: the one shared pool, as fitted to the pump
studies, where all insulin from the one cannula is in one depot.

A cascade of 12 SMBs totalling 7.85U (0.9, 0.6, 1.3, 0.4, 0.7, 0.5, 0.3, 0.8, 0.5, 0.4, 0.55 and 0.9U
at minutes 0, 10, 20, 35, 45, 60, 75, 90, 105, 120, 140 and 160; Python replica, default 8-minute CGM
lag, settled site, each SMB in 0.05U pulses at 1.5 U/min) never has more than 1.8U in the depot (2.1U
on a 1 U/h basal), below the 5U where crowding starts. So it absorbs the same at every dose
interaction and on any basal rate: its delivered insulin minus IOB reaches 50% / 90% of 7.85U after
159.8 / 281.6 minutes, as when every pulse absorbs alone. The previous constants crowded it: at a dose
interaction of 1 those points came 0.13 / 3.80 minutes later (0.19 / 5.78 on a 1 U/h basal), with up
to 1.98% of 7.85U more on board. With the 20-minute effect stage before that they gave 3.76 / 3.80
minutes and 1.75%, with the 8-minute one 0.13 / 3.80 minutes and 1.92%, and with the plasma held at 44
minutes 0.19 / 5.19 minutes and 2.75%, with the same pulses; the clamp fit, with depot and transit
crowded, gave 46.5 / 68.9 minutes and 23.2% against the same SMBs taken whole, one at a time.

Crowding, and with it the dose interaction, matters only while more than 5U is in the depot, which in
practice takes a bolus of more than 5U, alone or on top of insulin still there; smaller doses together
seldom stay above 5U for long (3U and 3U given at once reach 5.8U and add at most 0.005U to IOB). A
single bolus, minutes until 1 - (its own IOB)/dose reaches 0.5 / 0.9, and its activity peak (DI: dose
interaction; Python replica, default 8-minute CGM lag, settled site, the bolus in 0.05U pulses at 1.5
U/min, no basal unless stated):

| Dose | DI 1 (default) | DI 0.5 | DI 0 | DI 1, on 1 U/h | Previous constants, DI 1 |
|---|---|---|---|---|---|
| 5U | 80 / 195, peak 46 | 80 / 195, peak 46 | 80 / 195, peak 46 | 80 / 195, peak 46 | 77 / 196, peak 43 |
| 8U | 81 / 197, peak 48 | 81 / 197, peak 47 | 81 / 196, peak 47 | 81 / 197, peak 48 | 80 / 199, peak 47 |
| 10U | 83 / 198, peak 49 | 82 / 198, peak 48 | 81 / 197, peak 48 | 83 / 199, peak 50 | 81 / 201, peak 49 |
| 15U | 86 / 202, peak 54 | 85 / 201, peak 52 | 83 / 199, peak 50 | 87 / 203, peak 55 | 85 / 205, peak 53 |
| 20U | 90 / 206, peak 59 | 88 / 203, peak 56 | 85 / 201, peak 51 | 91 / 207, peak 60 | 88 / 208, peak 57 |

At DI 0 the larger boluses still come later, by the time the pump takes to give them (20U: 13
minutes). A smaller bolus on its own is the same at every dose interaction and on any basal rate (1U:
78 / 194, peak 45).

A basal rate started with no insulin on board (rate/60 U delivered at the end of every minute) reaches
50% / 90% of its steady-state activity after 79 / 195 minutes, at 0.5 and 1 U/h alike.

Below 1 the shared branches are the engine run at 1, one pool per category for all doses, and the
individual branches come from each amount's isolated curve, tabulated once on a 1-minute grid (the
table the bolus snooze uses) and kept in memory. Basal is one dose every minute, so the individual
branches are summed as runs of equal doses a minute apart, one per stretch at one rate: a run's sum is
a difference of the curve's running sums. Past the table's 600 minutes the rate is held, and a run's
sum there is a geometric series of one-minute steps, two steps however long the run. Requests that
keep falling at the same fraction of a minute, like the SMB IOB array's (now, now + 5 minutes, ...),
also get the curves tabulated shifted by that fraction. All of it equals the dose-by-dose sum to
rounding.

Every requested time is simulated over its own window, 480 minutes back to that time, and evaluated
there only. One loop run's SMB IOB array, 95 requests (now to now + 235 minutes, with and without a
zero temp, 8-minute CGM lag), takes about 36 ms at a dose interaction of 1 and 49 ms at 0.55 on two
days of closed-loop history (JVM on the cloud test machine, not a phone; the previous constants, timed
on the same machine: 31-43 ms). Before the windows were per request, every request simulated on to 8
hours past the present, evaluating some 190 other times along the way to fill a cache those requests
never hit, and summed the individual branches dose by dose: 530 ms at 0.5, 53 ms at 1.

The windows read the treatment history (boluses, temp basals, extended boluses, site changes) and
the profile basal of every minute. Each calculation run asks for about a thousand windows (autosens
and the IOB graph at every 5-minute time over a day, the SMB IOB arrays, the overview), every minute
with a 1-minute CGM, and each window used to query the database itself: four queries, and a profile
lookup for every one of its 480 minutes. The engine now loads the history once per calculation run,
for 48 hours back to 12 hours ahead (site changes from a week before that, the longest site ramp,
for the site's age), looks each minute's profile basal up once, and cuts every window's records from
that (the history browser gets a separate load around the day it shows). Any change to that history
(a bolus, temp basal, extended bolus, profile switch or site change) drops the loaded records the
moment it is saved. The database queries of a calculation run go from about 3000 to 4.

## CGM lag

A CGM measures interstitial glucose, which trails the blood by several minutes, and the sensor's own
smoothing adds more. AAPS compares the CGM's rate of change with the insulin's expected effect
(deviation = CGM delta - BGI), so with the effect computed in blood time, every SMB's effect is
counted before the CGM can show it. That reads as a rise unexplained by insulin, which invites the
next SMB. The tail of each dose shows the opposite error.

A preference (Insulin settings → Absorption Speed, New Site Speed and Ramp, Dose Interaction, CGM Lag, Pulse Size and Bolus Speed → CGM Lag,
`DoubleKey.InsulinTrafficJamCgmLag`, range 0-30 minutes, default 8) adds a stage C after the effect
stage, at the fixed rate kc = 1/lag:

    dC/dt = K_EFFECT*A - kc*C,   activity = kc*C,   IOB = D + X + A + C

Every dose's activity is then delayed and smoothed by about the lag, to when the CGM can see it,
and C, effect that has happened in the blood but not yet on the CGM, counts as insulin on board. A
dose's total effect is unchanged. A lone 1U bolus's activity peaks at 34 minutes with no lag, 40 at 5
minutes, 45 at 8 and 50 at 12 (Python replica). Insulin still enters the depot at its real time, so
crowding, treatment times and the SMB interval are untouched. The lag is the sensor's, not the
insulin's, so the speed setting doesn't scale it. The default of 8 minutes is a typical sensor delay
plus smoothing; 0 removes the stage.

`TrafficJamChain` advances the whole chain in closed form, one step for all four stages, for any
rates. Every term is a divided difference of exp(-x) at the scaled rates: two rates closer than 0.01
(times the step) by exp(-c) sinh(h) / h, three or four within 0.05 by a short series, otherwise by
splitting on the extreme rates. That matters because the depot's rate varies continuously and crosses
the plasma, effect and CGM rates, and a lag of 1/K_EFFECT (3.6 minutes) puts the CGM rate on the
effect rate. Against a 60-digit matrix exponential, from 0.0001 to 600 minutes with rates coinciding
to 1e-13, the relative error is at most 5e-12 (the unit test checks 1e-10). A step costs three
exp() calls, four with the lag, and some arithmetic.

## Micro-doses

A pump doesn't give a bolus all at once. It gives it in small pulses at its bolus speed: at 1.5 U/min,
a 0.05 U pulse every 2 seconds. The engine models every bolus and SMB that way, as the absorption fit
replays the pump studies' boluses, with two settings (Insulin settings → Absorption Speed, New Site
Speed and Ramp, Dose Interaction, CGM Lag, Pulse Size and Bolus Speed): the pulse size
(`DoubleKey.InsulinTrafficJamPulseSize`, 0.01-1 U, default 0.05) and the bolus speed
(`DoubleKey.InsulinTrafficJamBolusSpeed`, 0.1-10 U/min, default 1.5, the standard bolus speed in the
EPAR's pump study; AAPS's Medtrum driver expects 1 U/min). Basal, temp basals and extended boluses stay
one dose a minute. This used to be a switch, off by default; the absorption fit assumes the pulses, so
it no longer is.

Each pulse is a dose of its own, split by the dose interaction like any other. Its shared branch joins
the pool, so at a dose interaction of 1 a bolus enters over its delivery time. Its individual branch
absorbs as a lone dose of the pulse size, so below 1 the individual share of every bolus absorbs at
the depot's top rate, whatever the bolus's size. A lone bolus of up to 5U is the same at every dose
interaction (3U at speed 1, with the default lag, peaks at 45 minutes); a larger one is not: 20U peaks
at 59 minutes at a dose interaction of 1 and at 51 at 0.

The engine takes each minute of pulses together, at the pulses' average time: they enter the shared
pool at once, and their individual branches are that many copies of the pulse's isolated curve, summed
like a basal run. An SMB of up to 1.5U is one such chunk (0.5U at 9 seconds), 6U four of them, at 29,
89, 149 and 209 seconds. Every minute's pulses are given within it, so none moves by more than a
minute, and a bolus costs about what it did as one dose. On two days of closed-loop history, one loop
run's SMB IOB arrays take 36 ms at a dose interaction of 1 and 49 ms at 0.55, as when every bolus was
one dose (37 / 49 ms; JVM on the cloud test machine, not a phone); treating every pulse as a bolus of
its own takes 61-77 ms. Over a month of closed-loop history, at speeds 0.8-1.4 and dose interactions
0.1-1 with an 8-minute CGM lag, the chunked activity stays within 0.004 U/h of the pulse-by-pulse one
(checked with the earlier 8-minute effect stage and the previous constants). In the Python replica, on
a 1 U/h basal at speed 1, a bolus's largest gap is now 0.0004 U/h for 3U and 0.0030 for 6U, against
0.0043 and 0.0063 with the previous constants and the 2.5-minute effect stage.

A bolus still counts whole as insulin on board from its timestamp: the pulses still to come are on
board but not yet active. Some pump drivers record a bolus as it starts (AAPS's Medtrum driver does, with
the full amount), so a loop run during a long bolus still counts all of it. The bolus snooze and the SMB
interval (`lastBolusTime`) use the bolus as recorded. The insulin plugin's own single-dose curve (its
graph, and each treatment's IOB in the treatments list) gives a bolus the same pulses, at the dose
interaction set, and matches the engine for a lone bolus on a settled site given at a whole minute: its
activity to rounding, its IOB less the 0.18-0.24% still on board at the 480-minute horizon, which the curve
subtracts so that it ends at 0 there.

## Profile percentages and the profile baseline

A profile switch's percentage counts in the profile baseline only while it is in force: at the time the
IOB is for, or now for the forecast's minutes ahead. Over its whole run the baseline is then the switch's
rate, as the pump delivers it, so the insulin the percentage adds or withholds is not insulin on board,
neither in the IOB nor in the minutes ahead, and the loop works from the switch's rate as its basal. Once
another percentage is in force, the minutes of the ended one count at the profile's own rate, without
its percentage, exactly as a temp basal at its rate on the plain profile: the insulin a switch above 100%
added and is still on board is IOB, and the insulin a switch below 100% withheld is negative IOB, which
the loop then makes up. On a 1 U/h profile, 150% for 2 hours adds 1 U: none of it is IOB while the switch
runs, 0.65 U of it is when the switch ends, and 0.31 U an hour later (settled site, CGM lag 8 minutes).
Stock AAPS counts basal against the rate times the percentage in force at the time, so a switch's extra
insulin never shows as IOB, not even after it has ended while that insulin is still acting. A
percentage's run is the stretch of minutes up to that time with the same percentage, so setting the same
percentage again continues it. A switch to another profile, and a profile switch's time shift, set the
baseline as before: only the percentage is left out, once it has ended. This acts in the Lyumjev Compartment Model
only; the stock calculator used by the other insulin models is unchanged.

## The activity monitor's multiplier on the profile basal

AutoISF's activity monitor multiplies the profile basal rate: below 1 during and after activity (the
activity curve below), above 1 while it detects inactivity. The loop then knows the profile basal as the profile rate times
that multiplier and sets temp basals around it. The engine used to count basal against the plain
profile, so as soon as the multiplier was gone the loop no longer knew it: an hour at 0.7 on a 1 U/h
profile, with the loop delivering 0.7 U/h, showed -0.30 U of basal IOB at its end and -0.12 U two hours
later, which the loop then made up for.

Each AutoISF run now records the multiplier it applied (`ActivityMultiplierHistory`, kept in the
preferences for two days; the activity ratio whenever `determine_basal` applied it, for activity or
inactivity, unless a high or low temp target set the ratio instead). A run's multiplier holds until
the next run, or for 30 minutes if none follows. For every past minute it covers, the engine takes
profile basal x multiplier as that minute's profile basal, now and later: it is the profile baseline,
and the autosens-adjusted one too, since the activity multiplier replaced the autosens ratio then. The
delivered basal counts against it whatever the loop chose to deliver: the hour above leaves 0 U, during
and after it; a 20-minute zero temp inside it leaves the 0.7 U/h it withheld for those 20 minutes
(-0.24 U); a loop that delivered the plain profile rate anyway shows the 0.3 U/h above the lowered
profile basal as insulin on board (+0.30 U). The future minutes of the IOB arrays and of the zero-temp
projection keep the plain profile rate. This acts in the Lyumjev Compartment Model only; the stock calculator
used by the other insulin models is unchanged. When a weight of the activity curve or its floor changes,
the record is worked out again with the new values (see
[A changed weight or floor reworks the last two days](#a-changed-weight-or-floor-reworks-the-last-two-days)).

## Real multi-dose behavior

![Real 12-dose cascade replay: Pool Compartment vs TsunamiMods vs conventional Tsunami](traffic_jam_cascade.svg)

(Numbers in this section are for the depot-only version's constants.) Replaying a real 6.85U/12-SMB sequence from an actual device log (each fork's own
crowding mechanism included — this fork's pooled-depot rate, TsunamiMods' pooled-SC
time-warp) against the plain Tsunami model as a reference: this fork reaches a peak gap of
0.654U (9.6% of the total dose delivered) around 3.3h into the sequence, versus 0.557U
(8.1%) for TsunamiMods over the same replay. Both forks report meaningfully more IOB than
plain Tsunami would during a run of stacked SMBs; this fork's gap is still the larger of
the two, though the earlier widened refit brought it much closer to TsunamiMods' own
(previously 13.7% before that refit). Neither gap should be closed by preemptively raising
basal — it reflects the crowding model doing its job, not an error — but it's worth
knowing which fork is the gentler transition if switching between them.

# AndroidAPS with autoISF
* For documentation about AndroidAPS without autoISF, check the wiki:
  https://androidaps.readthedocs.io
* Everyone who’s been looping with AndroidAPS needs to fill out the form after 3 days of looping
  https://docs.google.com/forms/d/14KcMjlINPMJHVt28MDRupa4sz4DDIooI4SrW0P3HSN8/viewform?c=0&w=1

## What is autoISF?
AutoISF adds more power to the algorithm used in AndroidAPS by adjusting the insulin sensitivity
based on different scenarios (e.g. high BG, accelerating/decelerating BG, BG plateau). 
autoISF has many different settings to fine-tune these adjustments.
However, it is important to start with well-tested basal rate and settings for insulin sensitivity 
and carb ratios.

## Where to find documentation about autoISF
* Please visit ga-zelle’s repository [GitHub - ga-zelle/autoISF](https://github.com/ga-zelle/autoISF/tree/A3.4.0.0_ai3.2.0).
* The [**Quick Guide (bzw. Kurzanleitung)**](https://github.com/ga-zelle/autoISF/blob/A3.4.0.0_ai3.2.0/autoISF3.2.0_Quick_Guide.pdf) provides an overview of autoISF and its features


## Why do I get AutoISF here and not at ga-zelle's Repo?
* The vast majority of the AutoISF design and development effort was done by
  [ga-zelle](https://github.com/ga-zelle) with support from
  [swissalpine](https://github.com/swissalpine), [claudi](https://github.com/lutzlukesch),
  [BerNie](https://github.com/bherpichb), [mountrcg](https://github.com/mountrcg),
  [Bjr](https://github.com/blaqone), [Gohtraw](https://github.com/Gohtraw),
  [Koelewij](https://github.com/koelewij) and [myself](https://github.com/T-o-b-i-a-s).
* This repository here was created to provide a stable version of AndroidAPS with the current 
  autoISF extensions already integrated to simplify the build process.
* This branch https://github.com/T-o-b-i-a-s/AndroidAPS/tree/3.4.2.1+aisf3.2.0 uses
  [AndroidAPS 3.4.2.1](https://github.com/nightscout/AndroidAPS/releases/tag/3.4.2.1)
  from the official [Nightscout AndroidAPS](https://github.com/nightscout/AndroidAPS)
  repo as a base and adds autoISF 3.2.0 to it.

## What's new in autoISF Version 3.2.0 when compared to AutoISF 3.1.0
* Allows to plot the fitted parabola on the main screen in the main graph
  to visualize it and compare it against the other predictions
* Allows to plot the autoISF factors on the main screen in the subgraphs
  to visualize it and compare their individual contributions
* Allows to plot the effective IobTH on the main screen in a subgraph
  and visualize it and compare it against IOB and COB
* In the AAPS Client allow to show the script debug from the main app
  to understand what happend in the last loop and the reasons

## Why was autoISF not added to the current AndroidAPS "master" version 3.4.2.1?
* With AndroidAPS 3.3, autoISF was introduced as a plugin, but can only be enabled in dev mode
* The version available here makes the latest 3.2.0 version of autoISF available even without 
  dev mode

# Additions in this fork

This fork replaces AutoISF's step-based activity detection with a physiological activity curve, and adds
a sick-day percentage with a switch of its own on the profile page.

## Sick days

A sick day changes the insulin need by a percentage, as a profile switch percentage does, without being
one: a temporary profile switch can still go on top of it, and when that switch ends the sick day still
runs. It has a switch of its own at the bottom of the profile page (the Local Profile tab), with its
percentage beside it: from 50 to 250% in steps of 5, 120% unless set otherwise, so a stomach bug can lower
the need as well. Switched on, the sick day runs from then on until switched off; it does not end by
itself, and a notice on the home screen names it, and since when, for as long as it runs. The loop's log
names it too. The page under protection keeps the switch behind it as well.

While a sick day runs, "Sick since" beside the switch shows when its sick period started, and tapping it
moves that start, to an earlier time when the sickness began before it was switched on: the last time the
clock showed the time picked, today or yesterday, a day back at most, and not before a sick day switched
off earlier ended (picked earlier, it starts as that one ended and the two make one period). The carbs
on board, autosens and the graphs are then worked out again from that time, as if the sick day had run
since: the carb ratio and ISF of those hours are divided by the factor. What the loop gave then stays as
it was.

With the Lyumjev Compartment Model the insulin on board is worked out again too: the basal the loop gave
since then counts against the higher need, so the part of it still acting shows as missing insulin
(negative IOB) and the loop makes it up. On a 1 U/h profile at 130%, with the profile rate delivered all
along, moving the start 2 hours back makes up 0.39 U, 4 hours back 0.47 U, and 7 hours back or more
0.49 U: basal given longer ago has done its work, so going further back changes only the carbs and the
graphs.

While a sick day runs, AutoISF takes:

- the basal rate times its factor, and with it the limits that follow the basal rate (the maximum safe
  temp basal and the largest SMB);
- the ISF and the carb ratio divided by it, through the profile, so the loop, the bolus wizard and the
  carbs on board all take them, as from a percentage (the bolus wizard's ISF is AutoISF's average of the
  last 24 hours, which follows a sick day as it follows a percentage);
- iobTH times it, as the profile switch percentage.

A profile switch's percentage multiplies on top: an 80% switch for a workout on a 130% sick day gives
104%, and 130% again when the switch ends. The pump's own basal rate stays the profile's; the loop gives
the sick day's share as temp basals, so the sick day acts while the loop runs closed. For the same
reason the loop sets a neutral temp basal at the sick day's rate rather than cancelling the temp, also
on a pump set to skip neutral temps (Medtronic's setting), while a sick day runs. The activity curve's
effort part stays the same share of the basal rate, since basal x ISF does not change.

AAPS's insulin calculator counts the insulin on board against the profile's basal rate, so the extra
basal the loop gives while a sick day runs counts as insulin on board, as a temp basal above the profile
rate does. A new percentage set while the sick day runs starts a sick day at it that follows the one
before, and the two make one sick period; switching it off ends the period. Sick days need AutoISF: with
another APS the switch cannot be switched on (one running can still be switched off). They are kept in
the preferences for two days (`SickDays`), the percentage for the next one beside them.

The Lyumjev Compartment Model counts the factor in its profile baseline instead, as it counts a profile
switch percentage: while the sick day runs, the extra basal the loop gives for it is not insulin on
board, and once it has been switched off, the insulin it added and is still on board is. Over a sick
period the factor in force counts: changing the percentage does not turn what was given before into
insulin on board. Raised, the earlier hours fall short of the new need and show as negative insulin on
board; lowered, their extra shows as insulin on board. With another APS it leaves a running sick day
out.

## The activity curve

AutoISF's activity monitor turns the phone's steps into two ratios, the basal ratio (basal x ratio) and
the ISF ratio (the ISF divided and iobTH multiplied by it, the curve's recovery part, see below), with a
continuous curve built from exercise physiology (`ActivityCurve` in plugins/aps), in place of its two
steps (0.7, or 0.85, while the last 5 to 60 minutes held enough steps, and 1 again as soon as they did
not). With the Lyumjev Compartment Model the basal it takes off is not given back when it fades (see the end
of this section).

Every minute of steps gives an intensity, the metabolic rate above rest in units of the vigorous
threshold: 0 up to 40 steps/min (incidental and sporadic stepping in
[Tudor-Locke's cadence bands](https://pmc.ncbi.nlm.nih.gov/articles/PMC6029645)), 0.4 at 100 steps/min
(about 3 METs) and 1 at 130 (about 6 METs) after
[CADENCE-Adults](https://pmc.ncbi.nlm.nih.gov/articles/PMC6337834), 0.02 more per step/min beyond
(running), at most 2. Every minute counts at its own pace, spread evenly over it and the 4 minutes
after: the pools take the average of the last 5 minutes' intensities. So stop and go (a minute or two at
a walking pace, then a pause, as on errands or around the house) moves the ratio like the steady walk it
adds up to, instead of sending it back up in every pause, while a walk still counts from its first
minute and the work each minute adds stays the same. A minute at a walking pace counts even on its own:
one minute at 90 steps takes the ratio down to 0.83 over the 5 minutes and back to 0.88 two minutes
later. The intensity moves three pools, which every session pours into, so that any number of sessions
add up (in the code they are called fast, carry and late):

- effort: working muscle's own glucose uptake, which needs no insulin and follows the effort within
  minutes (time constant 5 minutes, after the heart-rate term of
  [Breton 2008](https://pmc.ncbi.nlm.nih.gov/articles/PMC2769710));
- carry-over: what of that uptake lingers once the effort stops. It fills toward the intensity while
  you move and empties with a 10-minute time constant, so it is all but gone half an hour after: in
  free-living data the fall in glucose went with the walking itself and did not go on after it (below);
- recovery: the raised insulin sensitivity of the hours after. It builds with the work done and
  saturates (Breton 2008), so that each further session adds less, as the muscle's glycogen to
  replace runs out, and it empties at a limited pace, as that glycogen is refilled:
  d(recovery)/dt = intensity x (1 - recovery) / 90 min - recovery / (0.01 + recovery) / 44 h, at most
  1/44 of its capacity an hour, at half that pace once it holds 0.01 (below). How much it raises the
  insulin sensitivity, 0.2 per unit at recovery weight 1, is fitted on free-living data (below).

The recovery used to fade by a fixed share, with a 10-hour time constant (Breton 2008;
[Dalla Man 2009](https://pmc.ncbi.nlm.nih.gov/articles/PMC2769836)): of what 45 minutes at intensity 1
leave, 77% was left 3 hours after, 35% after 11 and 9% a day after, and every session kept its last 5%
for 30 hours, a 30-minute walk as long as a long workout. The clamp studies that measured the glucose
needed after exercise hour by hour found a need that falls steadily, then ends. Held at an insulin
level, 10 adolescents with type 1 diabetes needed 5.1 g/h more glucose than on a day of rest in the
first hour after 45 minutes at 64% of their aerobic capacity, 4.1 at 3 hours, still 2.7 at 11 hours,
and not significantly more from 13 hours on ([Davey 2013](https://doi.org/10.1210/jc.2013-1169)); in
[McMahon 2007](https://doi.org/10.1210/jc.2006-2263), after 45 minutes at 55% in the late afternoon,
the need was raised during and 1.5 hours after, then again from 6.5 to 11.5 hours after, and not
later. Emptying at a limited pace gives that course: the pool falls by about the same amount every
hour, then ends. Fitted to Davey's course from 3 to 17 hours after, relative to the need at 3 hours
(the 13- and 15-hour points, not significant, at half weight), the pace scores 0.076 (weighted squared
error) where the 10-hour fade scored 0.147; with the 1-hour point too, 0.077 and 0.102. Within Davey's
own error bars both fit (chi-square 0.9 and 1.3 on 8 degrees of freedom): the pace is preferred because
it ends, as the need did, where the fade lingers into the next day. Of what 45 minutes at intensity 1
leave, 86% is left 3 hours after, 56% after 8, 39% after 11, 6% after 17 and
none after 20. A bigger session lasts longer: a 30-minute brisk walk is gone within 10 hours, 2 hours
at intensity 1 within 35. The recovery stays one pool that every session pours into, so more activity
never leaves less of it; and since a fuller pool takes longer to empty, two sessions can last longer
than both alone added up (two 45-minute sessions 6 hours apart: up to 0.14 more in the pool, 13 hours
after the second).

The sizes and the carry-over time are refitted on free-living data with step counts:
[BrisT1D](https://arxiv.org/abs/2507.17757) (19 young adults on pumps in the UK, 12 of them on
automated insulin delivery, about 7 months each, steps from a watch) and
[HUPA-UCM](https://data.mendeley.com/datasets/3hbcscwz44/1) (22 adults in Spain, mostly on injections,
steps from a Fitbit), as consolidated by [MetaboNet](https://arxiv.org/abs/2601.11505). Each person's
steps went through this curve, each 5-minute count spread evenly over its minutes, and the curve's
prediction was compared with what happened, each person against themselves:

- effort: daytime stretches (7:00 to 21:00) without logged carbs in the 3 hours before or a bolus in
  the 2 hours before, of people whose insulin does not follow their glucose (a fixed basal): the
  glucose over the next 30 minutes against the curve's uptake over them, the insulin acting and the
  hour of the day taken into account. Of the 8 people with at least 100 such stretches while walking,
  fitted one by one and pooled, the muscle took up 55 mg/dL per hour per unit of the two pools (95%
  interval 38 to 72) with a carry-over time constant of 10 minutes, which fitted better than the 40
  minutes before (6 of the 8 did best at 10 or 15 minutes, and fitted apart, the part after the walk
  came out at none, if anything a rise). The meta-analysis below agrees: with these pools its 80 mg/dL per hour are 42 to
  50 per unit;
- recovery: nights from midnight to 6 with the CGM worn, the overnight glucose slope at a fixed basal,
  or the insulin that automated delivery gave, against what the curve predicts if a unit of the pool
  raised the sensitivity by 1 (at a fixed basal the basal rate times an ISF from the 1800 rule, with
  automated delivery 1 - 1 / (1 + recovery)). Of the 12 people with 30 nights or more, pooled, 0.18 of
  it showed (95% interval -0.23 to 0.59), and people differed widely: two on automated delivery needed
  2 to 3 times as much, most none. After the most active days (about 12,900 steps in the 12 hours
  before midnight) glucose did not fall overnight and automated delivery gave 6% less insulin; after a
  logged workout or 30 minutes at a heart rate of 120 or more, 5 to 7% less. Hence 0.2 per unit. The
  course over the hours cannot be told from these nights (the 10-hour fade and the limited pace fitted
  them alike), so the limited pace fitted to Davey stays.

These are 33 people, mostly walking, so a bolder recovery may suit someone who exercises hard: the
recovery weight goes up to 5, the size of the clamp studies. Snacks not logged or insulin changed by
hand after activity could hide some of the recovery at a fixed basal; the insulin given by automated
delivery is the least exposed to that.

The basal ratio is Breton's glucose equation held flat: the muscle's own uptake takes out part of the
insulin need, and the raised sensitivity divides what is left,

    basal ratio = max(floor, (1 - effort weight x 55 mg/dL/h x (effort + carry-over) / (basal x ISF)) / (1 + recovery weight x 0.2 x recovery))

rounded to 0.01. Its two parts are the effort part, 1 - effort weight x 55 mg/dL/h x (effort +
carry-over) / (basal x ISF), the share of the basal rate the working muscle leaves, and the recovery
part, 1 / (1 + recovery weight x 0.2 x recovery). The muscle's uptake is set by the effort alone, 55 mg/dL
per hour per unit of the two pools; the profile's basal rate times its ISF at that hour, what the basal
rate clears per hour, only turns that glucose into the share of the basal rate whose insulin it
replaces. So the same walk takes the same insulin off at any hour, where a fixed share of the basal
rate made it larger in hours with a higher basal rate. AutoISF's own changes to the ISF are left out,
and the profile percentage changes nothing, since it moves the basal rate and the ISF in opposite
directions. The loop puts the basal ratio on the basal rate. The ISF and iobTH take the recovery part only,
max(0.5, 1 / (1 + recovery weight x 0.2 x recovery)), also rounded to 0.01: the effort part is glucose
the working muscle takes up without insulin, gone within half an hour of stopping, which the cut basal
rate already allows for. It makes no unit of insulin work better: the insulin on board acts for hours, so dividing
the ISF by it would tell the loop that all of that insulin works up to twice as well, and the loop
would hold back insulin it needs once the walk ends; cutting iobTH by it (as before, halving iobTH at
the floor during exercise) counted the same glucose a second time. The drop during a walk still
reaches the loop through the CGM readings. For the same reason determine_basal's assumed time for the
carbs not seen absorbing yet, 3 hours divided by the ratio, now takes the ISF ratio: it took the basal
ratio, which stretched it to 6 hours at the floor, as if the muscle's own uptake made a meal absorb
more slowly. The 55 mg/dL per hour were first 60, from a meta-analysis of ten structured-exercise
studies in type 1 diabetes
([García-García 2015](https://research.monash.edu/en/publications/quantifying-the-acute-changes-in-glucose-with-exercise-in-type-1-)):
glucose fell 4.4 mmol/L (80 mg/dL) per hour during exercise against rest, on exercise of about 45
minutes at a moderate intensity (1 to 1.2 here). They replace a share of the basal rate set from a
handful of activity episodes (2.5 times what the basal rate clears, per unit of the pools). The 90-minute
dose constant is an estimate. With the fitted size, 45 minutes of running leave about 7% less insulin
for the night after (4 to 12 hours after) and 2% less the next day (16 to 24 hours after); at recovery
weight 5, the size of the clamp studies, 26% and 9%. The
[exercise consensus](https://doi.org/10.1016/S2213-8587(17)30014-1) advises about 20% less at bedtime
after prolonged exercise (in [Campbell 2015](https://drc.bmj.com/content/3/1/e000085.full), with a 20%
basal cut, no one went low that night), more than the free-living nights showed. With the defaults and
a basal rate that clears 35 mg/dL an hour (for example 0.8 U/h at an ISF of 44), a 30-minute brisk walk
(110 steps/min) holds the floor while it lasts and for about 10 minutes after, and gives 0.91 half an
hour after, 0.97 an hour after and 1 after eight, while the ISF's ratio is 0.97 at its end, 0.97 two
hours after and 1 after eight; a 45-minute run holds the floor for about 20 minutes after it (the ISF's
ratio 0.91 an hour after) and gives about 0.93 over the night after, the ISF's ratio too.

Three settings replace the old activity scale factor: the lowest basal ratio (default 0.5, 0.2-1.0,
where 1.0 leaves the basal rate alone; the smaller of Zaharieva's two cuts, which were set 90 minutes
ahead, while the curve can only follow the steps), and the weights of the effort part and of the
recovery part (default 1.0, where 0 turns that part off; the effort weight goes up to 2, the recovery
weight up to 5, since people differ widely in it and 5 gives the size of the clamp studies; their keys
keep the parts' first names, `activity_fast_weight` and `activity_late_weight`, so the values set stay,
and now scale the refitted sizes). The floor bounds the basal
ratio alone: the effort part asks for the whole basal rate on any brisk walk, and the floor limits the
cut the curve makes ahead of what the CGM shows, while the loop can still go lower on the readings. The
ISF ratio has a fixed limit of its own, 0.5, so that insulin counts as at most twice as effective:
shared, the floor cut off the recovery when raised (at 0.7, the ISF held at 0.7 for hours after a long
workout instead of following the recovery from about 0.6) and let it go further when lowered (at 0.3,
with the recovery weight at 2, the ISF ratio reached 0.4 after a hard 90-minute workout). The late
pool saturates below 1, at 0.98 at the top intensity, so the ISF ratio stays above 0.84 at recovery
weight 1, and the limit holds only at recovery weight 5, after about 4.5 hours at the top intensity.
The time constants, the recovery's pace and the 40 steps/min threshold are fixed.

The steps are the phone's own step counter (StepService), or, with "Steps from smartphone sensor"
off, the watch's: the AAPS watch app (steps sampling on) now adds its last 10 completed minutes to the
step messages it sends every 40 seconds, and the curve waits up to 10 minutes for a minute to arrive
before counting it as no steps. The watch and phone apps have to be updated together, since an older
phone app cannot read the watch's new messages. The watch app places its counts the way the phone
does (below): at the step counter's own time stamps, with counts that come more than a minute late
spread over the time since. A watch that sleeps hands over minutes of steps at once when it wakes;
placed on arrival, they all fell into one 5-minute block and one minute, so a walk could show at a
running pace in the Steps graph and in the curve. The 10-minute wait (3 before) gives those steps
time to reach the phone at the minutes they were taken. The phone's step counter is started at app start and,
until it runs, again on every loop run: Android gives it only to an app that has the Physical activity
permission and does not start it later by itself, so a permission granted after AAPS started used to
leave the phone's steps at nothing until the next restart. While it is not running, the loop's log
says so, and why, where it would give the phone's steps. Each count is placed at the time the step
counter stamped it (the time of its last step), not when it arrived: a phone that sleeps hands over
minutes of counts at once when it wakes, and placed on arrival they all fell into one minute and read
as a burst far above the pace walked (an intensity of 2 at most, so 5 minutes of brisk walking counted
half or less, while a few steps around the house could count as activity). Counts that still come more
than a minute after the previous one, from a step counter that keeps no counts while the phone sleeps,
are spread evenly over the time since (the last 24 hours at most). The pools move on every loop run, over the completed
minutes since the last one (StepService now keeps 24 hours of minutes beside its 5-minute blocks, behind
a lock), also while the monitor is off, a high temp target sets the ratio or the phone lies still. They are kept in the preferences, so a restart loses only the steps of the time the app was
not running, which count as rest. The check that the phone moved in the last 15 minutes now only keeps
a phone lying on a desk from reading as inactivity; the curve applies regardless, and inactivity is
looked for only while the curve is at 1 (from the phone's counts, whichever device the curve uses).

A workout the steps cannot see, such as a gym session, a ride or a swim, can be marked by hand with two
automation actions: "Start workout" (an intensity, 1.0 unless set otherwise, and a time after which it
ends by itself, 90 minutes unless set otherwise) and "End workout". From the start until the end the
curve counts every minute at the workout's intensity at least, so the workout moves the pools as steps
at that pace would; steps during it count only where they make a minute more intense, so walking
between machines adds nothing on top. Intensity 1 is the curve's vigorous level (about 6 METs, as 130
steps a minute) and 2 its top. The longer the workout runs, the more the pools fill, with less for
each further minute as the late pool saturates: at intensity 1, the late pool at the end of 45 minutes
is about three fifths of what 90 minutes leave, after 150 minutes about 30% more. Automations set
up as user actions show as buttons on the home screen, so one press of an automation holding "Start
workout" alone gives the default workout, and a pair, "Start workout" with a time long enough and "End
workout", counts the workout as long as it lasts. A workout started again replaces the one running
(what the curve counted of it stays), and the loop's log names a running workout. It counts from the
press on: pressed afterwards, it puts the workout later than it was. Its ratio applies on top of
whatever a profile switch has set, so an older automation for the same workout should go, and a temp
target above 99 mg/dL keeps the ratio off while it runs, as for steps (the pools fill all the same).

A workout marked harder than 1.2 also counts the adrenaline of hard exercise, which has the liver put
out glucose for the working muscle. Held at a basal insulin level, people with type 1 diabetes needed
more glucose to keep their glucose level as exercise got harder, up to 50 to 65% of their aerobic
capacity, and none at 80% ([Shetty 2016](https://pubmed.ncbi.nlm.nih.gov/26765581/)): there the liver
made up for all of the muscle's uptake. So during a marked workout the uptake in the formula above,
effort + carry-over, is multiplied by 1 - the adrenaline share: none at 1.2 (about 7 METs), half at 1.4
and all of it from 1.6 on (about 9 METs, around 80% of a moderately fit adult's aerobic capacity). The
share moves toward that within minutes (time constant 5 minutes) and fades as fast once the workout
ends, while the carry-over pool's uptake goes on, so the effort part cuts the basal rate after a hard
workout rather than during it. The recovery part fills at the workout's full intensity, as before, and
still lowers the ratio during it. With the defaults and a basal rate that clears 35 mg/dL an hour, 90
minutes marked at 1.0 hold the floor from their first minutes until about 17 minutes after they end;
marked at 1.6, the ratio holds the floor for the first minutes only, is 0.87 after 20 minutes, follows
the recovery part (the ISF's ratio), 0.87 at the end, then holds the floor for about 20 minutes after
it. Steps never raise the adrenaline share: a runner's cadence hardly differs between an easy
jog, which lowers glucose, and a hard run. While the liver makes up for some of the uptake, the loop's
log says how much.

The graph menu on the home screen has a "Physical activity" graph (AutoISF, on the phone that loops;
named apart from the insulin's "Activity"). It shows the two ratios as the loop applied them, which is
all the curve does to the loop: the basal ratio (orange, thick) and the ISF ratio (purple), which iobTH
takes too, both 1 when the monitor applied none (a temp target sets the ratio instead, or the monitor
is off) and the same above 1 for inactivity. The label names them, "basal" and "ISF", in their colours.
The ISF line is drawn over the basal line, so both show where they are the same; where the basal line
runs below the ISF line, the gap is the muscle's own uptake, the effort part. The two parts themselves
stay in the loop's log. The basal ratio comes from the loop's own record of that multiplier
(`ActivityMultiplierHistory`, two days), so it reaches back before an update. The ISF ratio is kept
from each loop run in the preferences for two days (`ActivityCurveHistory`, at most one entry per 5
minutes, a stretch of equal values as its first and last entry) rather than in the database: a new
database column needs a migration, and installing a build without it afterwards would make Room drop
and rebuild the whole database (it falls back to that whenever a migration is missing). For the time
before the first loop run that recorded it, it is worked out once per app start beside the recorded
basal ratio: where that shows activity, from the step counts in the database, the phone's or the
watch's 5-minute counts, each spread evenly over its minutes and run through the same curve with the
current recovery weight and floor, after a day of counts before it to fill the pools; elsewhere it is
the basal ratio itself. So after an update or a new install the graph shows the last two days at once;
spread evenly, stop and go comes out lower there than in the loop's own record, and what the loop
recorded is not replaced, unless a weight or the floor changes (below). The entries of the versions
that kept the two parts instead are dropped and worked out again this way. The graph runs from 0 to 0.2 above
its highest value (at least 1), so that the lines, which rest at 1 without activity, stay clear of the
top edge. Adding the graph keeps the graph menu's earlier choices: a new graph type now starts off
instead of resetting them. The other lower graphs' labels name their lines in their colours too,
except deviations and the deviation slope, which are drawn in several colours and keep the plain text
colour.

### A changed weight or floor reworks the last two days

The weights and the floor only turn the curve's pools into ratios; the pools follow the steps (and the
workouts marked by hand) alone. So each loop run also keeps what the curve gave it (`ActivityCurveRuns`,
in the preferences for two days, at most one run per 5 minutes, the last): the pools, what the basal
rate cleared then (basal x ISF, for the effort part), and the ratio the monitor set where the curve gave
none (inactivity's, or 1), or that it set none at all (switched off, or a temp target set the ratio
instead). When the effort weight, the recovery weight or the floor changes, the basal ratios of the last
two days (`ActivityMultiplierHistory`, which the Lyumjev Compartment Model counts the delivered basal
against) and the ISF ratios (the graph's) are worked out again from those runs with the new values, as
the loop would have set them, by the same rule the loop decides with. Then all that is worked out from
them is calculated again from the first of those runs, a few seconds after the change, so the Physical
activity graph shows the two days as the new values would have had them. With the Lyumjev Compartment Model
the insulin on board is calculated again too, and the basal held back over them counts against the new
ratios: a higher weight or a lower floor counts more of the basal delivered then as insulin on board (the
body needed less of it), a lower weight or a higher floor less.
What the loop decided then stays as it was. The worked-out ratios change every 5 minutes, at the runs
kept, where the loop's own record changes with every run.

For the time before this version recorded its first run, the runs are worked out once per app start
from the stored step counts, as the graph's ISF ratio is (above): spread evenly over each 5 minutes,
which counts stop and go lower than the loop's own minutes, and without the workouts marked by hand.
What the monitor set beside the curve then comes from what the loop recorded: where it applied
activity's ratio, 1; where it applied inactivity's, that; where it applied none, none if the monitor is
switched off now or a temp target that switches it off (above 99 mg/dL) or sets the ratio (below 99, if
a low temp target lowers the sensitivity) was in force then, and 1 otherwise. So a change right after
the update reworks the whole two days as well.

### Basal held back is not given back

Activity lowers the basal need, and the curve lowers the basal rate by that much. When the curve fades,
the loop does not take the basal it held back for missed insulin and give it back: each loop run records
the ratio it put on the basal rate (`ActivityMultiplierHistory`, the graph's basal line), and the
Lyumjev Compartment Model counts those minutes' basal against the lowered rate, during the activity and after
it (see [The activity monitor's multiplier on the profile basal](#the-activity-monitors-multiplier-on-the-profile-basal)).
It is not a small amount: with the defaults the curve holds back about 1.75 U per 1 U/h of profile
basal over the 12 hours after a 30-minute brisk walk, and about 3.5 U after a 45-minute run. Counted
against the plain profile, as the engine did before the record existed, much of that would come back
as the curve faded.

It covers what the curve took off, with this insulin model:

- the other insulin models use AAPS's standard calculator, which does not read the record;
- basal the loop held back below the lowered rate (zero temps while glucose falls) still counts as
  missed, since it was below even the reduced need;
- while a high temp target sets the ratio ("high temp target raises sensitivity"), the activity
  monitor stands aside and the target's basal cut gets AAPS's usual handling: insulin on board is
  measured against the cut only while the target lasts, so the basal held back during it counts as
  missed once it ends;
- if the loop stops, a run's ratio holds for 30 minutes, then the profile rate applies.

To check it: during a walk, with the loop delivering the lowered rate, the basal part of the insulin on
board (tap IOB on the home screen) stays near 0 instead of going negative.

# Building
## How to build this branch within the Browser (Github Actions)
1. Sign in to Github, or [create a new Github Account](https://github.com/signup) if you do not 
   have one yet
2. Create a fork of this repo in your own account by pressing the "Fork" button. When asked, click
   the checkbox to "Copy the `3.4.2.1+aisf3.2.0` branch only".
   If you get the error message "No available destinations to fork this repository.", 
   you probably already have a fork of AndroidAPS. Github does not allow two forks of the same 
   base repository. You now have two options: 
   * __Simple__: If you do not know how to use the `git` command line tool and forking this repo does not
     work, you can create a clone of a [forkable copy of this repo](https://github.com/T-o-b-i-a-s/AndroidAPS-autoisf-clonable), 
     however you will then need to create your Github repository secrets again for this repo to be 
     able to use the browser build.
   * __Advanced__: If you are familiar with the `git` command line tool on your PC, you can use it to add this
     repository as a second remote, checkout this branch locally and push it to your already
     existing AndroidAPS repository. This will allow to reuse any existing Github repository secrets
     already created for using the browser build functionality for the official AndroidAPS version.
3. If you have never used the browser build before or you have used the forkable copy to create 
   your fork, now follow the [preparation steps](https://androidaps.readthedocs.io/de/latest/SettingUpAaps/BrowserBuild.html#preparation-steps) 
   to create secrets within your forked autoisf Repository. Make sure the secrets are created within 
   the repository that contains this autoisf branch. This is a one time step to setup the browser
   build and can be skipped if you already did it earlier. 
4. Now start the browser build using the Github Action 
   [aaps-ci](https://androidaps.readthedocs.io/de/latest/SettingUpAaps/BrowserBuild.html#aaps-ci-github-actions-to-build-the-aaps-apk). 
   At the moment when the description asks you to select the "master" branch, make sure to
   select this branch "3.4.2.1+aisf3.2.0" when setting the parameters to really create AndroidAPS
   with autoISF included.
5. After the build is completed, you can download the APK from your Google Drive that was used when
   setting up the Github repository secrets in step 3 

## How to build this branch in Android Studio
1. Get the latest version of Android Studio
2. Close any currently open projects in Android Studio
3. Create a new project by using the "Get from VCS" button to tell it to retrieve the source from a
   remote version control system
4. Use the url of this repository as a source (https://github.com/T-o-b-i-a-s/AndroidAPS.git). 
   Do **NOT** append any branch name or version number or other path, **just use the URL as 
   shown above**!
5. Now wait until Android has completed any initialization activities. As always deny any requests to upgrade Gradle. A "Gradle sync" might however be necessary.
6. Android Studio now shows the name of the current branch on the upper left within the title bar.
  * This will often be `master`, which contains a version of AndroidAPS without autoISF, 
    do **not** use the `master` branch
  * If it is not already selected, switch to the branch you want to build by clicking on the branch
    name, choosing "show more" under "Remote branches" and look for the name of
    the branch with an "origin/" prefix: e.g. `origin/3.4.2.1+aisf3.2.0`. Left-click that name and
    select "Checkout". 
7. The system will now create a local branch with the same name as the remote branch and switch to that branch, which is indicated by the name of
   the branch being shown in the upper right corner
8. You can now build the APK with Build -> Generate signed Bundle / APK
9. If you get an error about an incompatible JVM or Java Version, read the troubleshooting section within the official
   [AndroidAPS documentation](https://androidaps.readthedocs.io/en/latest/GettingHelp/TroubleshootingAndroidStudio.html#incompatible-gradle-jvm)
10. In case of any error messages during the build, try to first run a "Clean build" by selecting
    Build -> Clean to remove any remnants from previous builds and then start the APK build again.
11. If you experience recurring problems with building the APK, as a last resort consider to
    delete your current Android Studio completely, reinstall the most recent version and clone
    this repo into a new directory on your computer (different than the one you have used before).

### What can I do if the build does not work?
* Follow the instructions exactly as described. Carefully re-read all previous and the failing 
  step and try to start from scratch.
* Make sure you used "https://github.com/T-o-b-i-a-s/AndroidAPS.git" as the URL to "Get from VCS" 
  and none including the branch or version name
* If you have problems understanding English and need a translation, consider using an automatic
  translation tool such as https://www.deepl.com where you have to copy and paste the english text
  to get it translated or use [Google Translate](https://github-com.translate.goog/T-o-b-i-a-s/AndroidAPS?_x_tr_sl=en&_x_tr_tl=de&_x_tr_hl=de&_x_tr_pto=wapp)
  to automatically translate the whole page (target language is set to German in this example, but can be changed at the top).

General remark:
If you have been working with older AndroidAPS versions (2.x, 3.0, 3.1, 3.2, 3.3) before and this is the first time you build a 3.4 version,
please first build and run the regular AndroidAPS 3.4.x version from
https://github.com/nightscout/AndroidAPS and double-check that this works fine.
Only then upgrade to the version including autoISF.

For questions or feedback, please contact us at https://de.loopercommunity.org/t/woher-wie-autoisf/
