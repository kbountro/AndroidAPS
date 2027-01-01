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

Profile basal (the true baseline, evaluated as if nothing else was happening) is tracked independently as usual, at the plain profile's rate, the profile in force now without its percentage (see [The profile the computations use](#the-profile-the-computations-use)), following the same mechanism among its own doses only: each minute of profile basal interacts with the rest of the profile basal by the dose interaction value (see below), never with delivered insulin, so with no temp basal, no change of percentage and no other insulin running it evolves identically to delivered basal, and it is the same every day for the same profile. The IOB the loop uses (bolus IOB + net basal IOB) is total IOB minus profile basal IOB, where total IOB is all insulin on board at the site (boluses, SMBs, extended boluses and delivered basal), computed every minute as above. Above a dose interaction of 0, boluses, SMBs and extended boluses that take the depot above 5U also slow the delivered basal; the basal they hold back is part of total IOB, and AAPS shows it under net basal IOB even with no temp running. The zero-temp IOB used for the zero-temp prediction is the same difference from a run with delivered basal stopped one minute from now, IOB and activity both.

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
plus smoothing; 0 removes the stage. The same setting delays the activity curve's muscle uptake, for the
same reason: it too is compared against the CGM (see "The effort counted as insulin activity").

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

## The profile the computations use

Everything worked out over time - the insulin on board, the deviations, the carbs on board, the activity
curve and the graphs - is worked out as if the profile in force now had always been in force, without its
profile switch percentage (the plain profile, ProfileFunction.getPlainProfile). A profile edited in the
editor and a switch to another profile leave the past as it was worked out: what the body needs at a time of
day is what today's profile says it needs, on any day. A time shift in force now shifts it as it shifts the
profile. What a percentage in force adds to this is below.

What the pump really delivered is untouched: it ran the rate in force then, percentage and all, and that is
the insulin counted as given. The difference between the two is insulin on board - positive where more was
given than today's profile asks for, negative where less was. The loop doses on the profile in force as
before, percentage and all, so a percentage still raises or lowers what the pump delivers and still scales
the ISF the loop corrects with. Autotune, the history screens, the total daily dose and what is uploaded to
Nightscout read the profile that was really in force then.

When a switch brings in another profile, or the same one edited since, everything over time is worked out again
from the start - the insulin on board, the deviations, the carbs on board and the graphs - since the whole history
is now read with it. Everything that keeps a worked-out total of its own for a past time keeps the engine's result
generation with it (TsunamiIobEngine.resultVersion) and drops it when the engine drops its own, so no past time can
go on showing what it was first worked out as. A changed percentage has the same done, since it moves the rate
the minutes it runs are counted against; a switch that re-applies the same profile at the same percentage leaves
everything already worked out as it is.

A profile switch percentage in force is the one thing counted in the basal baseline, over the whole period it
runs and back over the percentage switches that follow each other up to it. Those minutes are counted against
the rate the pump runs - the profile's own rate times the percentage - so while a percentage runs it leaves no
insulin on board of its own: a boost is delivered as asked and the loop does not work against it, and a cut is
not made up. The minutes ahead in the forecast count it the same way, since the pump goes on delivering that
rate.

The moment no percentage is in force any more, every one of those minutes counts against the plain profile
again, now as well as in the past: the insulin a switch above 100% added and that is still acting becomes
insulin on board in one step and decays from there, and the insulin a switch below 100% withheld becomes
negative insulin on board, which the loop makes up. On a 1 U/h profile, 150% for 2 hours adds 1 U - none of it
insulin on board while the switch runs, 0.65 U of it the moment the switch ends, 0.31 U an hour later (settled
site, CGM lag 8 minutes). Stock AAPS counts basal against the rate times the percentage in force at the time,
so a switch's extra insulin never shows as insulin on board, not even once it has ended while that insulin is
still acting. The trade-off of counting it only while it runs is that the loop is blind to that insulin until
the switch ends, when it appears in one step; counting it against the plain profile throughout, which is what
the history browser does, is the other side of the same coin, and has the loop work partly against its own
boost.

The history browser is counted against the plain profile's own rate at all times, whether a percentage runs or
not, so a window it shows stays what it is however the percentage stands
(TsunamiAwareIobCobCalculator.atTheNormalPercentage); a sick day's factor counts there as it does here. The
insulin on board tile's dialog names the rate the basal is being counted against, so which of the two is in
force can be read off the screen.

The Lyumjev Compartment Model keeps the two apart minute by minute, delivered rate and baseline rate. The
stock calculator the other insulin models use is given the plain profile throughout, which is exact for temp
basals in U/h; there a percentage counts as a temp basal at its rate whether it runs or not, and a temp basal
given as a percentage of the pump's rate is taken as that percentage of the plain profile's rate, so a profile
changed since moves it with the baseline.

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
off earlier ended (picked earlier, it starts as that one ended and the two make one period). The insulin
on board, the carbs on board, autosens and the graphs are then worked out again from that time, as if the
sick day had run since: the basal the loop gave since then counts against the higher need, so the part of
it still acting shows as missing insulin (negative IOB) and the loop makes it up, and the carb ratio and
ISF of those hours are divided by the factor. What the loop gave then stays as it was. On a 1 U/h
profile at 130%, with the profile rate delivered all along, moving the start 2 hours back makes up 0.39 U,
4 hours back 0.47 U, and 7 hours back or more 0.49 U: basal given longer ago has done its work, so going
further back changes only the carbs and the graphs.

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
effort part takes up the same glucose, and is worth more insulin while a sick day divides the ISF, as a
profile switch percentage has it.

The Lyumjev Compartment Model counts the factor in the profile baseline while the sick day runs, as it
counts a profile switch percentage in force: the extra basal the loop gives for a sick day is not insulin
on board while it runs, and once it has been switched off, the insulin it added and is still on board is.
The history browser is where the two part - it counts a percentage against the plain profile whether one
runs or not, while a sick day's factor counts there as it does in the running app - since a sick day is a
statement that the body's own need has changed, while a percentage is insulin given on top of the need the
profile states. A new percentage set while
the sick day runs starts a sick day at it that follows the one before, and the two make one sick period,
over which the factor in force counts: changing the percentage does not turn what was given before into
insulin on board. Raised, the earlier hours fall short of the new need and show as negative insulin on
board; lowered, their extra shows as insulin on board. Switching it off ends the period. Sick days need
AutoISF: with another APS the switch cannot be switched on (one running can still be switched off), and
the engine leaves a running one out. They are kept in the preferences for two days (`SickDays`), the
percentage for the next one beside them.

## The activity monitor's multiplier on the profile basal

AutoISF's activity monitor multiplies the profile basal rate: below 1 while the raised insulin
sensitivity of the hours after activity lasts (the activity curve's recovery part, below), above 1 while
it detects inactivity. The working muscle's own uptake during activity is counted as insulin activity
instead, so it is no part of this multiplier
([The effort counted as insulin activity](#the-effort-counted-as-insulin-activity)). The loop then knows the profile basal as the profile rate times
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
used by the other insulin models is unchanged. When a weight of the activity curve or the CGM lag changes,
the record is worked out again with the new values (see
[A changed weight or CGM lag reworks the last two days](#a-changed-weight-or-cgm-lag-reworks-the-last-two-days)).

## The activity curve

AutoISF's activity monitor turns the phone's steps into the working muscle's glucose uptake, which the
loop counts as insulin activity (the effort part, see
[The effort counted as insulin activity](#the-effort-counted-as-insulin-activity)), and into two ratios
for the raised insulin sensitivity after it (the recovery part): the basal ratio (basal x ratio) and the
ISF ratio (the ISF divided and iobTH multiplied by it). It is a continuous curve built from exercise
physiology (`ActivityCurve` in plugins/aps), in place of its two steps (0.7, or 0.85, while the last 5 to
60 minutes held enough steps, and 1 again as soon as they did not). The basal the recovery part takes off
is not given back when it fades (see the end of this section).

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

The curve's two parts go to the loop in different ways. The effort part is the muscle's own uptake,

    uptake = effort weight x 55 mg/dL/h x (effort + carry-over) x (1 - the share the liver makes up for)

which the loop counts as insulin activity, now and in its predictions
([The effort counted as insulin activity](#the-effort-counted-as-insulin-activity)). The recovery part,

    recovery part = 1 / (1 + recovery weight x 0.2 x recovery)

is the recovery ratio, max(0.5, recovery part), rounded to 0.01, and the basal rate, the ISF and iobTH
all take it. The effort is in the insulin on board instead of in a ratio.

The uptake is set by the effort alone, 55 mg/dL per hour per unit of the two pools, in glucose: it is
turned into insulin with the ISF the loop turns insulin back into glucose with, so the same walk takes
up the same glucose at any hour and the insulin it is worth follows the ISF in force. The effort part
used to cut the basal rate by its share of what the basal rate clears, 1 - uptake / (basal x ISF), with
a floor setting as its bound. That withheld the right amount of insulin at the wrong time: basal held back
now acts an hour and more later, while the uptake comes and goes with the effort itself. With the
curve's own defaults, of the insulin action a 30-minute brisk walk's cut withheld, 6% went missing
during the walk, 13% in the half hour after, 43% in the hour after that and the rest later still.
The ISF and iobTH never took the effort part: it makes no unit of insulin work
better, since the insulin on board acts for hours, so dividing the ISF by it would tell the loop that
all of that insulin works up to twice as well; cutting iobTH by it (as before, halving iobTH at that
floor during exercise) counted the same glucose a second time. For the same reason determine_basal's
assumed time for the carbs not seen absorbing yet, 3 hours divided by the ratio, takes the ISF ratio: it
took the basal ratio, which stretched it to 6 hours at that floor, as if the muscle's own uptake made a
meal absorb more slowly. The 55 mg/dL per hour were first 60, from a meta-analysis of ten structured-exercise
studies in type 1 diabetes
([García-García 2015](https://research.monash.edu/en/publications/quantifying-the-acute-changes-in-glucose-with-exercise-in-type-1-)):
glucose fell 4.4 mmol/L (80 mg/dL) per hour during exercise against rest, on exercise of about 45
minutes at a moderate intensity (1 to 1.2 here). The 90-minute dose constant is an estimate. With the fitted size, 45 minutes of running leave about 7% less insulin
for the night after (4 to 12 hours after) and 2% less the next day (16 to 24 hours after); at recovery
weight 5, the size of the clamp studies, 26% and 9%. The
[exercise consensus](https://doi.org/10.1016/S2213-8587(17)30014-1) advises about 20% less at bedtime
after prolonged exercise (in [Campbell 2015](https://drc.bmj.com/content/3/1/e000085.full), with a 20%
basal cut, no one went low that night), more than the free-living nights showed. With the defaults, a
30-minute brisk walk (110 steps/min) takes up about 64 mg/dL an hour at its end, with about 10 mg/dL
still to come, and the ratio is 0.97 at its end, two hours after and 1 after eight; a 45-minute run takes
up about 176 mg/dL an hour and gives about 0.93 over the night after, the basal rate and the ISF alike.

Two settings replace the old activity scale factor: the weights of the effort part and of the recovery
part (default 1.0, where 0 turns that part off; the effort weight goes up to 2, the recovery weight up to
5, since people differ widely in it and 5 gives the size of the clamp studies; their keys keep the parts'
first names, `activity_fast_weight` and `activity_late_weight`, so the values set stay, and now scale
the refitted sizes). There was a third, the lowest basal ratio, from when the effort part cut the basal
rate as well: with the effort counted as insulin activity only the recovery is left, the basal rate and
the ISF ask the same question of it, and a separate bound for the basal rate has nothing left to bound.
It is gone, and the one ratio keeps the fixed limit of 0.5, so that insulin counts as at most twice as
effective. A settable floor would also have cut off the recovery when raised (at 0.7, the ratio held at
0.7 for hours after a long workout instead of following the recovery from about 0.6) and let it go
further when lowered (at 0.3, with the recovery weight at 2, it reached 0.4 after a hard 90-minute
workout). The late pool saturates below 1, at 0.98 at the top intensity, so the ratio stays above 0.84 at
recovery weight 1, and the limit holds only at recovery weight 5, after about 4.5 hours at the top
intensity. The time constants, the recovery's pace and the 40 steps/min threshold are fixed.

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
workout", counts the workout as long as it lasts. A workout started while one runs ends that one
there (what the curve counted of it stays), and the loop's log names a running workout. It counts from
the press on; a workout pressed late, or marked with the wrong length or intensity, can be set right
afterwards, and one not marked at all added (Treatments, Workouts tab: below). Its ratio applies on top of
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
ends, while the carry-over pool's uptake goes on, so the uptake comes after a hard workout rather than
during it. The recovery part fills at the workout's full intensity, as before, and still lowers the
ratios during it. With the defaults, 90 minutes marked at 1.6 take up almost nothing while they run,
and at their end about 17 mg/dL is still to come, as a brisk walk leaves: the uptake is back to 73 mg/dL
an hour five minutes after and is nearly gone half an hour after. Steps never raise the adrenaline share: a runner's cadence hardly differs between an easy
jog, which lowers glucose, and a hard run. While the liver makes up for some of the uptake, the loop's
log says how much.

The home screen shows the curve's two parts in two places, each in the unit that part is measured in, and
the main chart's "Activity" graph gains a second line.

The graph menu's **"Physical activity"** graph (AutoISF, on the phone that loops; named apart from the
insulin's "Activity") draws the effort part, in mg/dL an hour: thick and orange, the uptake the loop
counted as insulin activity, every 5 minutes up to now; thin and pale under it, what the muscle was
taking up then, which runs a CGM lag ahead of it, so the gap between the two lines is the glucose the
sensor had yet to show; and dashed from now on, what the loop expects if the activity carries on as it
takes it to, a minute at a time. The label names the two measured lines, "counted" and "in blood", in
their colours. The axis starts at 0 and reaches a tenth above the highest of them, at least 10 mg/dL an
hour so that a quiet day does not magnify the pools' last traces.

The **"Activity"** graph on the main chart keeps the insulin activity AAPS has always drawn, untouched, and
gains one line under it: the whole of what the loop acts on, the same activity with the working muscle's
uptake counted as insulin too, in the same U a minute, solid up to now and dashed ahead. The gap between
the two lines is the muscle's share. The uptake is turned into insulin with the profile's own ISF for that
time of day, never with the loop's variable sensitivity: AutoISF moves that one as a dosing lever rather
than as a measure of how much glucose a unit really moves, so it would make the line wander with a
heuristic. The loop's own arithmetic still uses determine_basal's `sens`, since dividing on the way in and
multiplying on the way out is what makes the glucose arrive intact there, whatever that ISF is; the graph
has nothing to cancel against, so it takes the calibrated one. The BGI line counts the muscle's uptake as
well, in glucose throughout, so no ISF enters that part (ahead of now it counts the uptake the loop
expects, as the loop's own predictions hold it); its insulin part is AAPS's own and still takes the loop's
ISF.

The recovery part is a sensitivity multiplier, so it is drawn with the other ones: **"Activity ISF"** in
the graph menu takes the same scale as AutoISF's own ISF factors, centred on 1. It is one line, the
recovery ratio the basal rate, the ISF and iobTH all take, 1 where the monitor applied none (a temp
target sets the ratio instead, or the monitor is off) and above 1 for inactivity.

The uptake is kept from each loop run in the preferences for two days (`ActivityEffortHistory`, at most
one entry per 5 minutes, a stretch of none as its first entry alone), and the recovery ratio beside it
(`ActivityCurveHistory`, at most one entry per 5 minutes, a stretch of equal values as its first and last
entry) rather than in the database: a new
database column needs a migration, and installing a build without it afterwards would make Room drop
and rebuild the whole database (it falls back to that whenever a migration is missing). For the time
before the first loop run that recorded it, it is worked out once per app start from the step counts in
the database, the phone's or the watch's 5-minute counts, each spread evenly over its minutes and run
through the same curve with the current recovery weight, after a day of counts before it to
fill the pools. So after an update or a new install the graph shows the last two days at once, from the
steps alone: a new install keeps the database but not the loop's own records, which the preferences hold
and no settings export carries. The basal multiplier the insulin engine counts the delivered basal
against (`ActivityMultiplierHistory`) is no longer drawn: it is the same recovery ratio seen from the
accounting's side, and the Activity ISF line already shows it. Where the loop's record does show a ratio, it decides what the monitor set
beside the curve (inactivity's where it applied that, and none at all where a temp target or a monitor
switched off left it none). Spread evenly, stop and go comes out lower there than in the loop's own
minutes, and what the loop recorded is not replaced, unless a weight or the CGM lag changes (below).

The basal ratio of those two days is worked out again as well, for every slot the steps cover. This is
not only for the graph. The insulin engine counts the basal delivered in a past minute against the profile
rate times that multiplier (see
[The activity monitor's multiplier on the profile basal](#the-activity-monitors-multiplier-on-the-profile-basal)),
so without it the basal the loop held back for activity reads as insulin that went missing, and the loop
gives it back in the hours after the exercise that saved it, which is the one direction that matters: an
install right after a walk would have the loop making up insulin it deliberately withheld. The curve
states what the basal need was, whatever was delivering at the time: basal given above that need was on
board and acted, whether a loop knew it or not, so the reconstruction asks only what the steps say and
not whether AutoISF was running. The insulin on board and the deviations are worked out again from the
first slot filled, a few seconds after the app starts. A stretch over which a temp target held is not left
out either: a target is not a basal need, so the basal withheld below the need over a high target counts
as it does anywhere, which is what AAPS does with it once the target ends in any case. What is
reconstructed is the current build's curve with the current settings, not whatever an older build applied
then, and with the activity monitor switched off nothing is written at all. The entries of the versions
that kept the two parts instead are dropped and worked out again this way. The graph runs from 0 to 0.2 above
its highest value (at least 1), so that the lines, which rest at 1 without activity, stay clear of the
top edge. Adding the graph keeps the graph menu's earlier choices: a new graph type now starts off
instead of resetting them. The other lower graphs' labels name their lines in their colours too,
except deviations and the deviation slope, which are drawn in several colours and keep the plain text
colour.

### The effort counted as insulin activity

The effort part is glucose the working muscle takes up without insulin, so the loop counts it as insulin
activity rather than as a cut in the basal rate (`EffortAccounting` in plugins/aps). Each run takes the
uptake of its own minute into the BGI, where it explains the fall in glucose as it happens instead of
leaving it in the deviations, and the glucose still to come into the predictions and the insulin on
board. Its forecast takes the effort to carry on at its current pace for a while and then fade: the
minutes still inside the 5-minute average are fed in, the adrenaline share fades, and every run starts
again from the pools as they are, so a walk that goes on is counted as it goes on.

How long it carries on is a setting, 20 minutes by default, and a workout marked by hand uses its own
remaining time instead, which beats any average. At 0 the forecast is the pools' own course if the
activity stopped this minute, which leaves 18 minutes' worth of the uptake of the moment to come: that is
the accounting, what the pools and the sensor already hold, but it is not what the loop should predict.
oref projects an unexplained fall for 30 minutes into eventual BG and fades it over an hour in the
prediction lines, 27.5 minutes' worth, so taking the effort out of the deviations and forecasting it at 18
minutes would leave the loop acting on about two thirds of the fall a walk produces. With the 20-minute
default it acts on 40 minutes' worth, which is the honest expectation for a bout that is still running:
oref's figure is a generic hedge against any unexplained fall, not a measurement of this one.

The default is measured rather than borrowed. In 17,265 fully observed movement bouts of 41 people in
BrisT1D and HUPA-UCM, from 5-minute step counts, bout durations are heavily skewed (median 10 minutes,
mean 13.5, 99th 75) and the mean time a bout still has to run rises with how long it has already run, from
16 minutes at 5 elapsed to 29 at an hour. Split by pace, though, that rise is all in the slow stepping: a
bout above 110 steps a minute had 19 minutes left to run on average and that hardly moved with elapsed
time (18.4 minutes at 5 elapsed, 19.9 at 20, 19.8 at 45). So for the intensities whose uptake matters a
constant is the measured answer, and 20 minutes is it; slow stepping lengthens as it goes (12.5 + 0.28 per
minute elapsed) and its uptake is small in any case. A proportional rule, expecting as long again as you
have already had, fits the same data four times worse than the constant.

After a quarter of an hour or more of steady movement the pools leave 9.5 minutes' worth of the uptake of
the moment still to come, (5 + 10) / 2 + 2: half of the uptake empties with the effort pool's 5 minutes
and half with the carry-over pool's 10, and the 5-minute average still holds 2 minutes' worth of the last
minutes' intensity. Both pools lose a fixed share a minute, so how full they are changes neither that
figure nor the shape. The CGM lag adds its own 8 minutes on top, since what the sensor has yet to show is
glucose the muscle has already taken up: 18 minutes' worth in all. A shorter bout leaves more of its work
still in the average, so its uptake can still be rising when the steps stop (a single minute's peaks 8
minutes later: 4 as the average empties and the lag after that). Stopping this minute, a 30-minute brisk
walk leaves about 17 mg/dL to come and a hard 90-minute workout about 17 mg/dL, almost all of the latter
after the adrenaline has faded; with the 20-minute carry-on the walk comes to about 39 mg/dL.

Steps are counted as they are taken, but the glucose they take up reaches the sensor a CGM lag later, so
the uptake goes through the same lag stage the insulin model puts on its own activity, at the same setting
(see "CGM lag"). Without it the uptake would come off the deviations before the readings it explains
arrive: at the default 8 minutes, 10 minutes into a brisk 30-minute walk the uptake in blood runs 2.0
mg/dL per 5-minute step ahead of what the CGM shows, against 5.3 mg/dL a step at the walk's own peak, and
9 minutes after the walk ends the same uptake runs 1.7 behind. A lag neither creates nor destroys
glucose: over the walk and the hours after, the two come to the same total; the stage adds exactly its own
8 minutes' worth of what it is showing, which is a property of any such lag and not a figure of this
curve's. The loop's log names both, "effort 58 of 64 mg/dL/h shown".

Whether the monitor applies the curve at all is a different question, and not one about glucose: it asks
whether the body is moving, so it reads the pools themselves, which follow the step counter at once. No lag
and no weight enter it -- the lag belongs on the glucose the sensor has to show, the weight on how much
that glucose is worth. It decides nothing about how much is counted, only whether a moving body can be
called inactive, which it could otherwise be for one loop run at the very start of a bout, before the
recovery part has built enough to round below 1 (about 6 minutes into a brisk walk). With both weights at 0
the curve asks for nothing, but a moving body is still not an inactive one, so the inactivity rule stays
off while the pools are warm.

The glucose is turned into insulin with the ISF the loop turns insulin back into glucose with
(determine_basal's `sens`, which AutoISF has already adjusted), so the glucose comes out the same
whatever that ISF is: dividing on the way in and multiplying on the way out cancel. Only the insulin it
is worth changes, more when insulin works less, which is what the IOB limits (maxIOB, iobTH) then see.
The insulin on board shown on the home screen and sent to Nightscout stays the insulin's own; the loop's
log names the uptake, the glucose still to come and the insulin it came to. A low or high temp target
that sets the sensitivity ratio itself switches the counting off along with the monitor.

The deviations of the past 5-minute steps take off the uptake the loop counted then
(`ActivityEffortHistory`, kept in the preferences for two days, at most one entry per 5 minutes, the
last; a stretch of runs that counted none keeps its first entry alone): a run's uptake holds until the
next run, at most 10 minutes. So autosens, the carbs on board and the deviation graph do not read the
glucose the muscle took up as a change in sensitivity or in how fast a meal absorbs, and the BGI graph
shows it beside the insulin's own. For the two days before the first run that recorded it, the uptake is
worked out once per app start from the stored step counts, as the graph's ISF ratio is, and counted as
none wherever the loop's record shows it cut the basal rate for the effort instead, which the insulin
engine still counts the delivered basal against.

### A changed weight or CGM lag reworks the last two days

The weights only turn the curve's pools into ratios; the pools follow the steps (and the
workouts marked by hand) alone. So each loop run also keeps what the curve gave it (`ActivityCurveRuns`,
in the preferences for two days, at most one run per 5 minutes, the last): the pools and the ratio the monitor set where the curve gave
none (inactivity's, or 1), or that it set none at all (switched off, or a temp target set the ratio
instead). The CGM stage is worked out again too, from the recorded pools at the lag in force now, so a
changed lag reworks the two days as the sensor would have shown them with it: the stage is stepped a minute
at a time over the uptake in blood taken to move evenly from one run's pools to the next, which tracks what
the loop's own stage saw to within half a mg/dL per hour on average (the curve's input is already a
5-minute average, so little happens between two runs that the pools at their ends do not show). Only the
first run of the record is seeded, as a sensor that has caught up. A change of the CGM lag therefore
reworks the two days as a weight does. When the effort weight, the recovery weight or the CGM lag changes,
the basal multipliers of the last two days (`ActivityMultiplierHistory`, which the IOB counts the
delivered basal against) and the recovery ratios (the graph's) are worked out again from those runs with
the new values, as the loop would have
set them, by the same rule the loop decides with. Then the insulin on board and all that is worked out
from it (autosens, carbs on board, the graphs) are calculated again from the first of those runs, a
few seconds after the change. So the Physical activity graph shows the two days as the new values would
have had them, and the basal held back over them counts against the new ratios: a higher recovery weight
counts more of the basal delivered then as insulin on board (the body needed less of it), a lower one
less. What the loop decided then stays as it was; only how it is counted
now changes. The worked-out ratios change every 5 minutes, at the runs kept, where the loop's own record
changes with every run.

For the time before this version recorded its first run, the runs are worked out once per app start
from the stored step counts, as the graph's ISF ratio is (above): spread evenly over each 5 minutes,
which counts stop and go lower than the loop's own minutes, and without the workouts marked by hand.
What the monitor set beside the curve then comes from what the loop recorded: where it applied
inactivity's ratio, that; where it applied activity's, 1; where it applied none, none if the monitor is
switched off now or a temp target that switches it off (above 99 mg/dL) or sets the ratio (below 99, if
a low temp target lowers the sensitivity) was in force then, and 1 otherwise. So a change right after
the update reworks the whole two days as well.

### A changed or added workout reworks the curve from where it changed

The workouts of the last two days are listed in the Treatments screen (Workouts tab, newest first).
Tapping one changes its start, its duration and its intensity, or removes it, and "Add a forgotten
workout" adds one that was never marked (by default 90 minutes at intensity 1, ending about now, to be
set to when it was). One still going on can be added too: it then runs on to its end as if started at
the time it was put, and "End workout" ends it. A workout cannot start in the future, nor be added or
moved back to more than two days ago (one listed that started before then can still be changed), nor
overlap another; such a change or addition is refused with the reason. Unlike a weight, a workout
changes the pools themselves, so the curve is run again: from the last loop run recorded before the
earlier of the old and the new start (an added workout's own), whose pools the change cannot have
touched, through every run after it, with the workouts as they are now and the steps the loop counted.
Each run records the minute its pools were brought up to (the loop waits up to 10 minutes for the
watch's steps), so the rerun stops at each run where the loop did, and a change with nothing else
different gives back the runs as recorded. The steps come from the step service where it still holds
them (in memory, since the app started) and, before that, from the step counts in the database, spread
evenly over their minutes, which counts stop and go a little lower than the loop did. The runs get their
new pools; the basal multipliers, the ISF ratios and the uptake are worked out again from them as for a
changed weight; the loop's next run takes the curve up from its new state; and the insulin on board and
all that follows from it are calculated again from the first run that changed. A change the runs do not
feel, such as the part of a running workout still ahead, recalculates nothing. A loop run under way
during the change is worked out again as soon as it has recorded, so it cannot undo the change. The
automation actions only start and end a workout now, and so never rework the past.

### Basal held back is not given back

The recovery after activity lowers the basal need, and the curve lowers the basal rate by that much.
When the curve fades, the loop does not take the basal it held back for missed insulin and give it back:
each loop run records the ratio it put on the basal rate (`ActivityMultiplierHistory`, the graph's basal
line), and the Lyumjev Compartment Model counts those minutes' basal against the lowered rate, while the
recovery lasts and after it (see
[The activity monitor's multiplier on the profile basal](#the-activity-monitors-multiplier-on-the-profile-basal)).
With the defaults the recovery part holds back about 0.15 U per 1 U/h of profile basal over the 12 hours
after a 30-minute brisk walk, and about 0.9 U after a 45-minute run; at recovery weight 5, the size of
the clamp studies, about 0.65 U and 3.4 U. Counted against the plain profile, as the engine did before
the record existed, much of that would come back as the curve faded.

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
