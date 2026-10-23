# Embedded migration catalog

The release server contains the ordered SQLite migration catalog in the jar.
This directory is an inspection copy of the versioned migration definitions;
it is not a database and must not be edited in place to upgrade user data.

Startup runs the catalog transactionally, verifies version/name/checksum, and
uses a user data root selected by configuration.
