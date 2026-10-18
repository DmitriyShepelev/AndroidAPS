# Meal Logger local journal

Meal Logger saves new meals, injections, workouts, and check-ins in a private SQLite
database in the phone's no-backup app storage. Saving a meal no longer uploads it to Nightscout or
automatically requests an AI suggestion. Injections recorded with **Record injection
taken** do not alter pump delivery, displayed AAPS IOB, or loop calculations.
Optional AI dose previews must be explicitly enabled and requested; those previews
send the selected meal and context to the configured external service.

Tap a favorite or recent meal to log a new copy with its saved portions, or use
the edit control to adjust a template. The History button opens the local journal;
injections, meals, workouts, and check-ins can be corrected there. Workout start
and finish are saved to the same event.

On first use, the journal imports the **five most recent meals** from the old
preferences cache. Older Nightscout meals are **not** imported. The Export button
lets you choose a date range and a JSON file location using Android's document
picker. The export includes journal events and read-only CGM, AAPS bolus, temporary
basal, and extended-bolus records. It does **not** reconstruct the scheduled basal
profile or guarantee that an AAPS bolus corresponds to a journal injection. Review
the file before sharing it: it contains sensitive health data. Exports are manual;
keep a copy outside the phone if you need protection against phone loss.
Favorite foods, meal templates, and the five-item recent shortcut still use
existing AAPS preferences, which may follow the app's Android backup settings.
