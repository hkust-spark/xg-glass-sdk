from __future__ import annotations

import pytest

from xg_glass_cli import java


@pytest.mark.parametrize(("raw", "expected"), [("17", 17), ("21", 21), ("25", 21), ("11", 17), ("latest", 17)])
def test_requested_jdk_stays_within_what_the_cli_accepts(monkeypatch, capsys, raw, expected) -> None:
    monkeypatch.setenv("XG_JAVA_MAJOR", raw)

    assert java._default_managed_jdk_major() == expected
    assert ("not supported" in capsys.readouterr().out) == (raw != str(expected))
