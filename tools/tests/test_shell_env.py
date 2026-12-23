from __future__ import annotations

from pathlib import Path

import pytest

from xg_glass_cli import shell_env


@pytest.fixture
def shell(monkeypatch, tmp_path):
    """A fake home directory plus switches for which tools the current terminal already has."""
    present = {"java": False, "android": False, "flutter": False}
    monkeypatch.delenv("XG_NO_PERSIST_ENV", raising=False)
    monkeypatch.delenv("FLUTTER", raising=False)
    monkeypatch.setattr(Path, "home", lambda: tmp_path)
    monkeypatch.setattr(shell_env, "_is_usable_java_home", lambda _home: present["java"])
    monkeypatch.setattr(shell_env, "_find_env_android_sdk", lambda _env: "/sdk" if present["android"] else None)
    monkeypatch.setattr(shell_env.shutil, "which", lambda _name: "/flutter/bin/flutter" if present["flutter"] else None)
    return present, tmp_path / ".zshrc"


def _persist(java: str = "/jdk") -> None:
    shell_env._persist_env_macos_zshrc(java_home=java, android_sdk="/sdk", flutter_bin="/flutter/bin/flutter")


def test_exports_survive_when_a_later_terminal_already_has_the_tools(shell) -> None:
    present, zshrc = shell
    _persist()
    first = zshrc.read_text(encoding="utf-8")
    assert 'export JAVA_HOME="/jdk"' in first

    present.update(java=True, android=True, flutter=True)
    _persist()

    assert zshrc.read_text(encoding="utf-8") == first


def test_updating_one_tool_keeps_the_other_sections(shell) -> None:
    present, zshrc = shell
    flutter_dir = Path("/flutter/bin")
    zshrc.write_text("alias ll='ls -l'\n", encoding="utf-8")
    _persist()

    present.update(android=True, flutter=True)
    _persist(java="/new-jdk")

    text = zshrc.read_text(encoding="utf-8")
    assert text.startswith("alias ll='ls -l'\n")
    assert 'export JAVA_HOME="/new-jdk"' in text
    assert "/jdk\"" not in text.replace("/new-jdk", "")
    assert 'export ANDROID_HOME="/sdk"' in text
    assert f'xg_glass_prepend_path "{flutter_dir}"' in text  # backslashes on Windows CI
    assert text.count("# Java\n") == text.count("# Android SDK\n") == text.count("# Flutter\n") == 1


def test_nothing_is_written_when_no_tool_is_missing(shell) -> None:
    present, zshrc = shell
    present.update(java=True, android=True, flutter=True)

    _persist()

    assert not zshrc.exists()
