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

## The activity curve

AutoISF's activity monitor turns the phone's steps into two ratios, the basal ratio (basal x ratio) and
the ISF ratio (the ISF divided and iobTH multiplied by it, the curve's recovery part, see below), with a
continuous curve built from exercise physiology (`ActivityCurve` in plugins/aps), in place of its two
steps (0.7, or 0.85, while the last 5 to 60 minutes held enough steps, and 1 again as soon as they did
not).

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
two days (`ActivityMultiplierHistory`) and the ISF ratios (the graph's) are worked out again from those
runs with the new values, as the loop would have set them, by the same rule the loop decides with. Then
all that is worked out from them is calculated again from the first of those runs, a few seconds after
the change, so the Physical activity graph shows the two days as the new values would have had them.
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
