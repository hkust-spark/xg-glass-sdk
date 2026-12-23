from __future__ import annotations

import pytest

from xg_glass_cli import flutter
from xg_glass_cli.config import XgConfig


@pytest.fixture
def frame_module(monkeypatch, tmp_path):
    module = tmp_path / "sdk" / "third_party" / "frame" / "frame_module"
    module.mkdir(parents=True)
    (module / "pubspec.yaml").write_text("name: frame_module\n", encoding="utf-8")
    monkeypatch.setattr(flutter, "_ensure_sdk_local_properties", lambda _sdk: None)
    monkeypatch.setattr(flutter, "_find_flutter_cmd", lambda: None)
    monkeypatch.setenv("XG_NO_FLUTTER_DOWNLOAD", "1")
    return tmp_path


def test_flutter_is_not_needed_without_frame(frame_module) -> None:
    flutter._ensure_flutter_module_ready(frame_module, XgConfig(sdk_path="sdk", devices="simulator"))


def test_flutter_is_needed_with_frame(frame_module) -> None:
    with pytest.raises(RuntimeError, match="install Flutter"):
        flutter._ensure_flutter_module_ready(frame_module, XgConfig(sdk_path="sdk", devices="frame"))
