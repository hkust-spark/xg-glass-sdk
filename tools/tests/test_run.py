from __future__ import annotations

import argparse
import subprocess
from pathlib import Path

import pytest

from xg_glass_cli import adb, cli, commands
from xg_glass_cli.constants import DEFAULT_CONFIG_FILE, _DEVICE_VIDEO_PATH


def test_generated_project_run_sim_builds_boots_installs_and_launches(monkeypatch, tmp_path) -> None:
    calls = []
    args = _run_args(tmp_path, sim=True, serial="emulator-5554")

    monkeypatch.setattr(commands, "_apply_simulator_build_settings", lambda project, enabled: calls.append(("sim", project, enabled)))
    monkeypatch.setattr(commands, "_resolve_sim_video", lambda run_args: calls.append(("resolve_video", run_args.local_video)) or None)
    monkeypatch.setattr(
        commands,
        "_apply_sim_video_build_setting",
        lambda project, device_path: calls.append(("video_build_config", project, device_path)),
    )
    monkeypatch.setattr(commands, "cmd_build", lambda build_args: calls.append(("build", build_args.project, build_args.variant)))
    monkeypatch.setattr(commands, "_ensure_emulator_running", lambda serial=None: calls.append(("ensure_emulator", serial)))
    monkeypatch.setattr(commands, "cmd_install", lambda install_args: calls.append(("install", install_args.project, install_args.serial)))
    monkeypatch.setattr(commands, "_run_project", lambda run_args: calls.append(("launch", run_args.project, run_args.serial)) or 0)

    assert commands.cmd_run(args) == 0

    assert calls == [
        ("sim", tmp_path.resolve(), True),
        ("resolve_video", None),
        ("video_build_config", tmp_path.resolve(), ""),
        ("build", str(tmp_path.resolve()), "debug"),
        ("ensure_emulator", "emulator-5554"),
        ("install", str(tmp_path.resolve()), "emulator-5554"),
        ("launch", str(tmp_path.resolve()), "emulator-5554"),
    ]


def test_generated_project_run_sim_wires_local_video_before_build_and_pushes_after_boot(monkeypatch, tmp_path) -> None:
    calls = []
    video = tmp_path / "clip.mp4"
    args = _run_args(tmp_path, sim=True, local_video=str(video))

    monkeypatch.setattr(commands, "_apply_simulator_build_settings", lambda project, enabled: calls.append(("sim", enabled)))
    monkeypatch.setattr(commands, "_resolve_sim_video", lambda run_args: calls.append(("resolve_video", run_args.local_video)) or video)
    monkeypatch.setattr(
        commands,
        "_apply_sim_video_build_setting",
        lambda project, device_path: calls.append(("video_build_config", project, device_path)),
    )
    monkeypatch.setattr(commands, "cmd_build", lambda _args: calls.append(("build",)))
    monkeypatch.setattr(commands, "_ensure_emulator_running", lambda serial=None: calls.append(("ensure_emulator", serial)))
    monkeypatch.setattr(commands, "_push_video_to_device", lambda path, serial=None: calls.append(("push_video", path, serial)))
    monkeypatch.setattr(commands, "cmd_install", lambda _args: calls.append(("install",)))
    monkeypatch.setattr(commands, "_run_project", lambda _args: calls.append(("launch",)) or 0)

    assert commands.cmd_run(args) == 0

    assert calls == [
        ("sim", True),
        ("resolve_video", str(video)),
        ("video_build_config", tmp_path.resolve(), _DEVICE_VIDEO_PATH),
        ("build",),
        ("ensure_emulator", None),
        ("push_video", video, None),
        ("install",),
        ("launch",),
    ]


def _write_app_gradle(project: Path) -> Path:
    app_gradle = project / "app" / "build.gradle.kts"
    app_gradle.parent.mkdir(parents=True)
    app_gradle.write_text(
        """android {
    defaultConfig {
        buildConfigField("boolean", "XG_SIMULATOR", "false")
        buildConfigField("String", "XG_SIM_VIDEO_PATH", "\\"\\"")
    }
    splits {
        abi {
            include("arm64-v8a", "armeabi-v7a")
        }
    }
}
""",
        encoding="utf-8",
    )
    return app_gradle


def _stub_sim_run(monkeypatch, *, video: Path | None = None) -> None:
    monkeypatch.setattr(commands, "_resolve_sim_video", lambda _args: video)
    monkeypatch.setattr(commands, "_ensure_emulator_running", lambda serial=None: None)
    monkeypatch.setattr(commands, "_push_video_to_device", lambda path, serial=None: None)
    monkeypatch.setattr(commands, "cmd_install", lambda _args: None)
    monkeypatch.setattr(commands, "_run_project", lambda _args: 0)


def test_run_sim_leaves_the_project_ready_for_real_glasses(monkeypatch, tmp_path) -> None:
    app_gradle = _write_app_gradle(tmp_path)
    original = app_gradle.read_text(encoding="utf-8")
    built = []
    _stub_sim_run(monkeypatch, video=tmp_path / "clip.mp4")
    monkeypatch.setattr(commands, "cmd_build", lambda _args: built.append(app_gradle.read_text(encoding="utf-8")))

    assert commands.cmd_run(_run_args(tmp_path, sim=True)) == 0

    assert '"XG_SIMULATOR", "true"' in built[0]
    assert "x86_64" in built[0]
    assert _DEVICE_VIDEO_PATH in built[0]
    assert app_gradle.read_text(encoding="utf-8") == original


def test_run_sim_restores_settings_after_a_failed_build(monkeypatch, tmp_path) -> None:
    app_gradle = _write_app_gradle(tmp_path)
    original = app_gradle.read_text(encoding="utf-8")
    _stub_sim_run(monkeypatch)

    def fail_build(_args):
        raise RuntimeError("build failed")

    monkeypatch.setattr(commands, "cmd_build", fail_build)

    with pytest.raises(RuntimeError, match="build failed"):
        commands.cmd_run(_run_args(tmp_path, sim=True))

    assert app_gradle.read_text(encoding="utf-8") == original


def test_run_sim_keeps_edits_made_during_the_build(monkeypatch, tmp_path) -> None:
    app_gradle = _write_app_gradle(tmp_path)
    _stub_sim_run(monkeypatch)

    def edit_during_build(_args):
        app_gradle.write_text(app_gradle.read_text(encoding="utf-8") + "// my edit\n", encoding="utf-8")

    monkeypatch.setattr(commands, "cmd_build", edit_during_build)

    assert commands.cmd_run(_run_args(tmp_path, sim=True)) == 0

    result = app_gradle.read_text(encoding="utf-8")
    assert result.endswith("// my edit\n")
    assert '"XG_SIMULATOR", "false"' in result
    assert "x86_64" not in result


def test_generated_project_run_without_sim_keeps_launch_only(monkeypatch, tmp_path) -> None:
    calls = []
    args = _run_args(tmp_path, sim=False)

    monkeypatch.setattr(commands, "_apply_simulator_build_settings", lambda *_args, **_kwargs: calls.append(("sim",)))
    monkeypatch.setattr(commands, "cmd_build", lambda _args: calls.append(("build",)))
    monkeypatch.setattr(commands, "_ensure_emulator_running", lambda serial=None: calls.append(("ensure_emulator", serial)))
    monkeypatch.setattr(commands, "cmd_install", lambda _args: calls.append(("install",)))
    monkeypatch.setattr(commands, "_run_project", lambda run_args: calls.append(("launch", run_args.project)) or 0)

    assert commands.cmd_run(args) == 0

    assert calls == [("launch", str(tmp_path))]


def test_generated_project_run_sim_without_video_resets_stale_build_config(monkeypatch, tmp_path) -> None:
    _write(
        tmp_path / "app" / "build.gradle.kts",
        """
        android {
            defaultConfig {
                buildConfigField("boolean", "XG_SIMULATOR", "false")
                buildConfigField("String", "XG_SIM_VIDEO_PATH", "\\"/data/local/tmp/old.mp4\\"")
            }
            splits {
                abi {
                    include("arm64-v8a", "armeabi-v7a")
                }
            }
        }
        """,
    )
    monkeypatch.setattr(commands, "_resolve_sim_video", lambda _args: None)

    assert commands._prepare_simulator_run_project(tmp_path, _run_args(tmp_path, sim=True)) is None

    app_gradle = (tmp_path / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    assert 'buildConfigField("String", "XG_SIM_VIDEO_PATH", "\\"\\"")' in app_gradle


def test_quick_run_threads_devices_and_sim_to_init(monkeypatch, tmp_path) -> None:
    captured = {}
    entry = tmp_path / "MyEntry.kt"
    entry.write_text("package com.example\nclass MyEntry\n", encoding="utf-8")
    sdk = tmp_path / "sdk"
    template = sdk / "templates" / "kotlin-app"
    template.mkdir(parents=True)

    monkeypatch.setattr(commands, "resolve_sdk", lambda _raw_sdk, subcommand: sdk)
    monkeypatch.setattr(commands, "_resolve_quick_run_template", lambda resolved_sdk: template)
    monkeypatch.setattr(commands, "cmd_init", lambda init_args: captured.setdefault("init_args", init_args) or 0)
    monkeypatch.setattr(commands, "_copy_kt_into_project", lambda *_args: None)
    monkeypatch.setattr(commands, "_prepare_simulator_run_project", lambda project, args: captured.setdefault("sim_project", project) or None)
    monkeypatch.setattr(
        commands,
        "_build_install_run_project",
        lambda project, args, *, ensure_simulator, sim_video: captured.update(
            {
                "project": project,
                "ensure_simulator": ensure_simulator,
                "sim_video": sim_video,
            }
        )
        or 0,
    )

    args = _run_args(
        tmp_path,
        sim=True,
        kt_file=str(entry),
        save=str(tmp_path / "saved"),
        entry_class="com.example.MyEntry",
        devices="even",
    )

    assert commands.cmd_run(args) == 0

    init_args = captured["init_args"]
    assert init_args.devices == "even"
    assert init_args.sim is True
    assert captured["ensure_simulator"] is True


@pytest.mark.parametrize("sim", [False, True])
def test_quick_run_without_devices_threads_default_none(monkeypatch, tmp_path, sim) -> None:
    captured = {}
    entry = tmp_path / "MyEntry.kt"
    entry.write_text("package com.example\nclass MyEntry\n", encoding="utf-8")
    sdk = tmp_path / "sdk"
    template = sdk / "templates" / "kotlin-app"
    template.mkdir(parents=True)

    monkeypatch.setattr(commands, "resolve_sdk", lambda _raw_sdk, subcommand: sdk)
    monkeypatch.setattr(commands, "_resolve_quick_run_template", lambda resolved_sdk: template)
    monkeypatch.setattr(commands, "cmd_init", lambda init_args: captured.setdefault("init_args", init_args) or 0)
    monkeypatch.setattr(commands, "_copy_kt_into_project", lambda *_args: None)
    monkeypatch.setattr(commands, "_prepare_simulator_run_project", lambda _project, _args: None)
    monkeypatch.setattr(commands, "_build_install_run_project", lambda *_args, **_kwargs: 0)

    args = _run_args(
        tmp_path,
        sim=sim,
        kt_file=str(entry),
        save=str(tmp_path / "saved"),
        entry_class="com.example.MyEntry",
    )

    assert commands.cmd_run(args) == 0

    init_args = captured["init_args"]
    assert init_args.devices is None
    assert init_args.sim is sim


def test_run_project_prefers_template_main_activity(monkeypatch, tmp_path) -> None:
    calls = []
    args = _run_args(tmp_path, sim=False)

    monkeypatch.setattr(commands, "_find_adb_cmd", lambda: "adb")

    def fake_run(cmd, **kwargs):
        calls.append((cmd, kwargs["cwd"]))
        return subprocess.CompletedProcess(cmd, 0, stdout="Starting: Intent { cmp=com.example.xgglassapp/.MainActivity }\n")

    monkeypatch.setattr(commands.subprocess, "run", fake_run)

    assert commands._run_project(args) == 0

    assert calls == [
        (
            ["adb", "shell", "am", "start", "-n", "com.example.xgglassapp/.MainActivity"],
            str(tmp_path.resolve()),
        )
    ]


def test_run_project_falls_back_to_monkey_for_custom_activity(monkeypatch, tmp_path) -> None:
    am_calls = []
    fallback_calls = []
    args = _run_args(tmp_path, sim=False, package="com.example.custom")

    def fake_am_start(cmd, **kwargs):
        am_calls.append((cmd, kwargs["cwd"]))
        return subprocess.CompletedProcess(
            cmd,
            0,
            stdout="Error type 3\nError: Activity class {com.example.custom/.MainActivity} does not exist.\n",
        )

    monkeypatch.setattr(commands, "_find_adb_cmd", lambda: "adb")
    monkeypatch.setattr(commands.subprocess, "run", fake_am_start)
    monkeypatch.setattr(commands, "_run", lambda cmd, cwd: fallback_calls.append((cmd, cwd)))

    assert commands._run_project(args) == 0

    assert am_calls == [
        (
            ["adb", "shell", "am", "start", "-n", "com.example.custom/.MainActivity"],
            str(tmp_path.resolve()),
        )
    ]
    assert fallback_calls == [
        (
            ["adb", "shell", "monkey", "-p", "com.example.custom", "-c", "android.intent.category.LAUNCHER", "1"],
            tmp_path.resolve(),
        ),
    ]


def test_adb_has_device_respects_requested_serial(monkeypatch) -> None:
    monkeypatch.setattr(adb, "_find_adb_cmd", lambda: "adb")

    def fake_check_output(_cmd, **_kwargs):
        return "List of devices attached\nemulator-5554\tdevice\n102f25a6\tdevice\n"

    monkeypatch.setattr(adb.subprocess, "check_output", fake_check_output)

    assert adb._adb_has_device(None) is True
    assert adb._adb_has_device("emulator-5554") is True
    assert adb._adb_has_device("missing-serial") is False


def test_adb_has_device_rejects_offline_or_unauthorized_requested_serial(monkeypatch) -> None:
    monkeypatch.setattr(adb, "_find_adb_cmd", lambda: "adb")

    def fake_check_output(_cmd, **_kwargs):
        return (
            "List of devices attached\n"
            "emulator-5554\toffline\n"
            "102f25a6\tunauthorized\n"
            "emulator-5556\tdevice\n"
        )

    monkeypatch.setattr(adb.subprocess, "check_output", fake_check_output)

    assert adb._adb_has_device("emulator-5554") is False
    assert adb._adb_has_device("102f25a6") is False
    assert adb._adb_has_device("emulator-5556") is True


def test_build_install_run_project_propagates_video_push_failure(monkeypatch, tmp_path) -> None:
    video = tmp_path / "clip.mp4"
    args = _run_args(tmp_path, sim=True)
    calls = []

    monkeypatch.setattr(commands, "cmd_build", lambda _args: calls.append("build"))
    monkeypatch.setattr(commands, "_ensure_emulator_running", lambda serial=None: calls.append(("ensure", serial)))

    def fail_push(_path, serial=None):
        calls.append(("push", serial))
        raise subprocess.CalledProcessError(1, ["adb", "push"])

    monkeypatch.setattr(commands, "_push_video_to_device", fail_push)
    monkeypatch.setattr(commands, "cmd_install", lambda _args: pytest.fail("install should not run after push failure"))
    monkeypatch.setattr(commands, "_run_project", lambda _args: pytest.fail("launch should not run after push failure"))

    with pytest.raises(subprocess.CalledProcessError):
        commands._build_install_run_project(tmp_path, args, ensure_simulator=True, sim_video=video)

    assert calls == ["build", ("ensure", None), ("push", None)]


def _run_args(
    project: Path,
    *,
    sim: bool,
    serial: str | None = None,
    local_video: str | None = None,
    package: str | None = None,
    kt_file: str | None = None,
    save: str | None = None,
    keep_tmp: bool = False,
    entry_class: str | None = None,
    sdk: str | None = None,
    devices: str | None = None,
) -> argparse.Namespace:
    return argparse.Namespace(
        project=str(project),
        variant="debug",
        module="app",
        config=DEFAULT_CONFIG_FILE,
        serial=serial,
        package=package,
        kt_file=kt_file,
        save=save,
        keep_tmp=keep_tmp,
        entry_class=entry_class,
        sdk=sdk,
        sim=sim,
        devices=devices,
        local_video=local_video,
        video_url=None,
    )


def _write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


@pytest.mark.parametrize(
    ("flags", "expected"),
    [([], ":phone:assembleRelease"), (["--variant", "debug", "--module", "app"], ":app:assembleDebug")],
)
def test_build_uses_variant_and_module_from_config_unless_overridden(monkeypatch, tmp_path, flags, expected) -> None:
    _write(tmp_path / DEFAULT_CONFIG_FILE, 'variant: "release"\nmodule: "phone"\n')
    ran = []
    monkeypatch.setattr(commands, "_run", lambda cmd, **_kwargs: ran.append(cmd))
    monkeypatch.setattr(commands, "_persist_env", lambda **_kwargs: None)
    monkeypatch.setattr(commands, "_ensure_flutter_executables", lambda: None)
    monkeypatch.setattr(commands, "_gradlew_path", lambda project: project / "gradlew")
    monkeypatch.setattr(commands, "_ensure_java_runtime", lambda _env: None)
    monkeypatch.setattr(commands, "_resolve_android_sdk", lambda: None)
    monkeypatch.setattr(commands, "_ensure_flutter_module_ready", lambda _project, _cfg: None)
    monkeypatch.setattr(commands, "_find_flutter_cmd", lambda: None)

    assert cli.main(["build", "--project", str(tmp_path), *flags]) == 0

    assert ran[-1][-1] == expected
