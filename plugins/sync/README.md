# Meal Logger local journal

Meal Logger saves new meals, injections, workouts, and check-ins in a private SQLite
database in the phone's no-backup app storage. Saving a meal no longer uploads it to Nightscout or
automatically requests an AI suggestion. Injections recorded with the **Injection taken**
chip (dialog: **Record injection taken**) also create/update an AAPS treatment, affecting displayed IOB but never
delivering insulin. The per-injection **Include in loop IOB** control is off by
default; enabling it can change automated insulin delivery. AAPS may sync
treatments to Nightscout if NSClient is configured to upload them. Do not
record the same syringe dose again via Treatments or a meal-linked insulin field.
Old journal-only injections remain journal-only when edited to avoid duplicating
any corresponding treatment you might have entered separately. If an AAPS save
fails, the journal marks the injection pending; retry that same entry from History
instead of creating another. Nightscout restore may not preserve `accountInLoop`
and may default restored treatments to included in the loop.
Optional AI dose previews must be explicitly enabled and requested; those previews
send the selected meal and context to the configured external service.

The screen is search-first. Journal actions (injection, workout, check-in, low treatment,
history, export) are chips at the top. Typing in the search field filters the **Saved** tabs
(Recent, Meals, Foods, My foods) immediately; tapping **Search** or the keyboard's
search key also queries the food databases, shown separately under **Database results**.
Tap a recent or favorite meal to log a new copy with its saved portions, or use
the edit control to adjust it. Deleting a custom food asks for confirmation. The
History chip opens the local journal;
injections, meals, workouts, check-ins, and low treatments can be corrected there. Tapping the
**Workout** chip logs a workout immediately at the current time using the last
workout name (no start/finish step); change its name, start time, optional duration
(minutes, saved as the event's `endTimestamp`), or notes from History.
The edited name becomes the default for the next tap.
Hold an entry in History to delete it after
confirming. Deleting an injection recorded in AAPS also invalidates its linked AAPS
treatment (lowering IOB, as deleting it from Treatments would); older journal-only
injections are removed from the journal only. Deleting a meal also removes it from
the Recent shortcut. Deletions can't be undone.

On first use, the journal imports the **five most recent meals** from the old
preferences cache. Older Nightscout meals are **not** imported. The Export chip
lets you choose a date range and a JSON file location using Android's document
picker. The export (schema version 2) includes journal events and read-only AAPS data:
CGM readings, boluses (with `journalEventId` linking each to its journal injection),
temporary basals, extended boluses, effective profile switches, the reconstructed
scheduled basal (`scheduledBasalSegments`), temporary targets, pod/sensor changes,
loop suspensions, and carbs entered in AAPS. The scheduled basal is what AAPS used,
not verified pump delivery, and is unknown before the first recorded profile switch.
The file's `limitations` field explains how to interpret each section. Review
the file before sharing it: it contains sensitive health data. Exports are manual;
keep a copy outside the phone if you need protection against phone loss.
Favorite foods, meal templates, and the five-item recent shortcut still use
existing AAPS preferences, which may follow the app's Android backup settings.

**Check-ins** record hunger and energy on 1–5 scales, optional weight (lb), and an
optional note. The **Low treatment** chip saves the fast carbs taken, optional glucose
before treatment, and a reason. Low treatments, including the **Glucose tab** chip
(one 4 g tablet), are journal-only and do not add carbs to AAPS.

## Food search

There is no database selector. Each search runs in parallel against:

- **Your saved foods**: custom and favorite foods containing every query word, ranked first.
- **USDA FoodData Central**: lab-analyzed plain foods (Foundation, SR Legacy, FNDDS)
  and US branded labels submitted by manufacturers.
- **Open Food Facts**: crowd-sourced US packaged foods.
- **FatSecret**: included automatically once credentials are entered in settings.

The same product from different sources (matched by UPC/EAN) is merged into one result. Manufacturer
label data takes precedence; missing fields such as fiber, serving grams, or a photo
are filled from the other sources. Results are ranked by how well the name and brand match
the query, with plain foods favored unless a brand is named. Each result shows its source
and whether nutrition is per serving or per 100 g. Barcode scans query every source the
same way.

If a source fails or times out after 12 seconds, results from the others are still shown with a
note. USDA's shared demo key allows only a few searches per hour; enter a free personal key
from https://fdc.nal.usda.gov/api-key-signup in Meal Logger settings. Complete searches
are cached in memory for 6 hours and barcode lookups for 24 hours. Search queries and scanned
barcodes are sent to these services; meals and journal data are not.
