# Licence of `borders.bin`

`feature/map/src/main/resources/fieldtick/borders.bin` contains country boundary polygons derived from
OpenStreetMap admin_level=2 boundary relations (simplified to about 10 m and clipped to the LiDAR providers'
coverage boxes).

Contains information from OpenStreetMap, © OpenStreetMap contributors, made available under the
Open Database Licence 1.0 (<https://opendatacommons.org/licenses/odbl/1-0/>; see
<https://www.openstreetmap.org/copyright>). This file is a derived database and is offered under the same ODbL.
The generator (`build_borders.py`), the query, the snapshot timestamp and the SHA-256 of the input are in this
directory, so the file can be reproduced.

The rest of FieldTick (source code, other resources) is under the Apache License 2.0 (see `LICENSE`); `borders.bin`
is a separate data file in the app and is not part of that grant.
