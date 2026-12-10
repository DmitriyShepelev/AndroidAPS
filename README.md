> **Modified fork** of [nightscout/AndroidAPS](https://github.com/nightscout/AndroidAPS) by Dmitriy Shepelev (2025–2026), licensed under AGPL-3.0. Changes include Omnipod DASH safety alerts and fixes, a stop-bolus control, correction-dose suggestions in Record Injection, watch sleep-detection automation, a meal/journal logger, Samsung Health sync and a Diabetes Copilot AI assistant. Not affiliated with the AndroidAPS project; not a medical device; use at your own risk.

# AAPS
* Check the wiki: https://wiki.aaps.app
*  Everyone who’s been looping with AAPS needs to fill out the form after 3 days of looping  https://docs.google.com/forms/d/14KcMjlINPMJHVt28MDRupa4sz4DDIooI4SrW0P3HSN8/viewform?c=0&w=1

[![Support Server](https://img.shields.io/discord/629952586895851530.svg?label=Discord&logo=Discord&colorB=7289da&style=for-the-badge)](https://discord.gg/4fQUWHZ4Mw)

[![CircleCI](https://circleci.com/gh/nightscout/AndroidAPS/tree/master.svg?style=svg)](https://circleci.com/gh/nightscout/AndroidAPS/tree/master)
[![Crowdin](https://d322cqt584bo4o.cloudfront.net/androidaps/localized.svg)](https://translations.aaps.app/project/androidaps)
[![Documentation Status](https://readthedocs.org/projects/androidaps/badge/?version=latest)](https://wiki.aaps.app/en/latest/?badge=latest)
[![codecov](https://codecov.io/gh/nightscout/AndroidAPS/branch/master/graph/badge.svg?token=EmklfIV6bH)](https://codecov.io/gh/nightscout/AndroidAPS)

DEV: 
[![CircleCI](https://circleci.com/gh/nightscout/AndroidAPS/tree/dev.svg?style=svg)](https://circleci.com/gh/nightscout/AndroidAPS/tree/dev)
[![codecov](https://codecov.io/gh/nightscout/AndroidAPS/branch/dev/graph/badge.svg?token=EmklfIV6bH)](https://codecov.io/gh/nightscout/AndroidAPS/tree/dev)

## Building

The Samsung Health sync module depends on the proprietary Samsung Health Data SDK, which is not included in this repository. Download `samsung-health-data-api-1.0.0.aar` from the [Samsung Developer portal](https://developer.samsung.com/health/data/overview.html) and place it in `plugins/sync/libs/` (both `app` and `plugins:sync` reference it from there; you may also keep a copy in `app/libs/`). The project will not compile without it.

The meal logger and Diabetes Copilot features talk to a self-hosted backend ([AndroidAPSBackend](https://github.com/DmitriyShepelev/AndroidAPSBackend)); the default URL is the placeholder `https://your-backend.example.com`, so set your own backend URL in the app preferences.
