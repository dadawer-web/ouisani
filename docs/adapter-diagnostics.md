# Adapter diagnostics

The diagnostic command checks the complete first-contact path without
requiring a model or cloud account:

```powershell
cd E:\ouisani\aios-sdk-python
python -m tools.neuron_adapter_diagnose --mode fake
python -m tools.neuron_adapter_diagnose --mode fake --json
```

It reports these independent checks:

* `handshake`: v1 describe and registration identity;
* `schema`: operation discovery, version and unknown-optional-field rule;
* `auth`: an invalid ephemeral credential is rejected without printing it;
* `heartbeat`: a structured AVAILABLE health sample;
* `cursor`: start, result Artifact, event page and cursor resume;
* `cancel`: start followed by a confirmed idempotent cancel;
* `action-gate`: a missing canonical host authorization is DENY and performs
  no side effect.

For a real local adapter, keep the session credential in an environment
variable and pass only its name:

```powershell
$env:NEURON_ADAPTER_TOKEN = '<set outside the repository>'
python -m tools.neuron_adapter_diagnose --mode live `
  --base-url http://127.0.0.1:8080/api/v1/adapter `
  --token-env NEURON_ADAPTER_TOKEN
```

Linux/macOS:

```bash
export NEURON_ADAPTER_TOKEN='<set outside the repository>'
python3 -m tools.neuron_adapter_diagnose --mode live \
  --base-url http://127.0.0.1:8080/api/v1/adapter \
  --token-env NEURON_ADAPTER_TOKEN
```

Do not paste a real credential in shell history or use a URL query parameter.
The diagnostic output intentionally prints only status, error code and safe
counts.  `fake` mode is a deterministic test substitute; a PASS there is not
an external Provider or production deployment certification.

