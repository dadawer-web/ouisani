# Adapter v1 version and deprecation policy

This policy is part of the public onboarding contract.

* `1.x` is a compatible family.  Producers may add optional fields and
  consumers ignore unknown optional fields.
* Required fields, field meaning, operation result semantics, authentication
  rules, and identity scope are not changed in a minor release.
* Removing/renaming a field, making an optional field required, or changing
  retry/idempotency semantics requires a new major schema version.
* A peer rejects an unsupported major before executing `start` and returns
  `UNSUPPORTED_SCHEMA_VERSION` with a trace ID.
* Preview compatibility is provided by an adapter, not by scattered branches
  in Runtime or Mission.  Every Preview call gets `DEPRECATION_NOTICE` with
  accepted version, v1 version, sunset date and migration reference.
* Conformance results expire when the protocol major/minor or declared
  capability manifest changes.  A self-declared Governance level never
  outranks the current report.
* Secret values, opaque cursors, internal class names and database details are
  never versioned public fields.

Migration checklist:

1. Negotiate the v1 schema before registration.
2. Keep the old Preview client behind the compatibility adapter during the
   deprecation window.
3. Run the same conformance cases against both versions.
4. Publish the structured deprecation notice before the sunset date.
5. Remove Preview only after the documented window and a migration report.

