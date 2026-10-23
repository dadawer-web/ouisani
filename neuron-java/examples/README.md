# Local Alpha examples

The Local Alpha launcher can mount the built-in adapter and an optional loopback
HTTP reference adapter. The HTTP reference adapter is a test/local fixture only;
it is not a production provider and must not be exposed beyond loopback.

Use `scripts/start-local.ps1` on Windows or `scripts/start-local.sh` on Linux/macOS.
The launcher creates runtime logs, session cookies and PID metadata only below
the configured user data root. It never deletes a database or source checkout.
