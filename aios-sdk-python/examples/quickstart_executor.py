"""The 60-minute quickstart entry point.

It reuses the public structured-text Executor and runs entirely offline.  A
real deployment replaces the FakeTransport with a configured HttpTransport;
the Executor implementation and v1 DTOs do not change.
"""

from __future__ import annotations

from .structured_text_executor import main


if __name__ == "__main__":
    main()

