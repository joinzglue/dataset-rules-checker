"""Тесты запуска Clojure-модуля через runner.py."""

from __future__ import annotations

import subprocess
from pathlib import Path
from typing import Any

import pytest

from checker.csv_io import read_dataset
from checker.groups import build_request
from checker.runner import ClojureRunnerError, default_clojure_dir, run_clojure

REPO_ROOT = Path(__file__).resolve().parents[2]


def test_run_clojure_missing_deps_edn_raises(tmp_path: Path) -> None:
    with pytest.raises(ClojureRunnerError, match="deps.edn"):
        run_clojure({"rules_path": "rules/base.json", "records": []}, clojure_dir=tmp_path)


def test_run_clojure_missing_rules_path_raises() -> None:
    with pytest.raises(ClojureRunnerError, match="rules_path"):
        run_clojure({"records": []})


def test_run_clojure_nonzero_exit_propagates_stderr(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    (tmp_path / "deps.edn").write_text("{}", encoding="utf-8")

    def fake_run(*args: Any, **kwargs: Any) -> subprocess.CompletedProcess[str]:
        return subprocess.CompletedProcess(
            args=["clojure"], returncode=1, stdout="", stderr="Неизвестная операция 'foo'."
        )

    monkeypatch.setattr("checker.runner.build_clojure_command", lambda req, resp: ["clojure"])
    monkeypatch.setattr("checker.runner.subprocess.run", fake_run)

    with pytest.raises(ClojureRunnerError, match="Неизвестная операция 'foo'"):
        run_clojure({"rules_path": "rules/base.json", "records": []}, clojure_dir=tmp_path)


def test_run_clojure_timeout_raises(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    (tmp_path / "deps.edn").write_text("{}", encoding="utf-8")

    def fake_run(*args: Any, **kwargs: Any) -> subprocess.CompletedProcess[str]:
        raise subprocess.TimeoutExpired(cmd="clojure", timeout=1.0)

    monkeypatch.setattr("checker.runner.build_clojure_command", lambda req, resp: ["clojure"])
    monkeypatch.setattr("checker.runner.subprocess.run", fake_run)

    with pytest.raises(ClojureRunnerError, match="Превышено время ожидания"):
        run_clojure(
            {"rules_path": "rules/base.json", "records": []},
            clojure_dir=tmp_path,
            timeout=1.0,
        )


def test_run_clojure_missing_or_invalid_response_raises(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    (tmp_path / "deps.edn").write_text("{}", encoding="utf-8")

    def fake_run_empty(*args: Any, **kwargs: Any) -> subprocess.CompletedProcess[str]:
        return subprocess.CompletedProcess(args=["clojure"], returncode=0, stdout="", stderr="")

    monkeypatch.setattr("checker.runner.build_clojure_command", lambda req, resp: ["clojure"])
    monkeypatch.setattr("checker.runner.subprocess.run", fake_run_empty)

    with pytest.raises(ClojureRunnerError, match="без создания файла ответа"):
        run_clojure({"rules_path": "rules/base.json", "records": []}, clojure_dir=tmp_path)

    def fake_run_bad_json(cmd: list[str], *args: Any, **kwargs: Any) -> subprocess.CompletedProcess[str]:
        Path(cmd[2]).write_text("{broken", encoding="utf-8")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")

    monkeypatch.setattr(
        "checker.runner.build_clojure_command",
        lambda req, resp: ["clojure", str(req), str(resp)],
    )
    monkeypatch.setattr("checker.runner.subprocess.run", fake_run_bad_json)

    with pytest.raises(ClojureRunnerError, match="Не удалось разобрать JSON-ответ"):
        run_clojure({"rules_path": "rules/base.json", "records": []}, clojure_dir=tmp_path)


def test_default_clojure_dir_env_override(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setenv("CHECKER_CLOJURE_DIR", str(tmp_path))
    assert default_clojure_dir() == tmp_path.resolve()


def test_run_clojure_real_integration_base_sample() -> None:
    dataset = read_dataset(REPO_ROOT / "examples" / "sample_base.csv")
    request = build_request(dataset, REPO_ROOT / "rules" / "base.json")

    response = run_clojure(request)

    assert response["classes"] is None
    assert response["stats"] == {
        "total": 7,
        "label_counts": {"positive": 4, "negative": 2, "positve": 1},
        "issue_counts": {"empty-text": 1, "duplicate": 1, "label-conflict": 1},
    }
    codes = {issue["code"] for issue in response["issues"]}
    assert codes == {"empty-text", "duplicate", "label-conflict"}


def test_run_clojure_real_rules_error_is_readable(tmp_path: Path) -> None:
    bad_rules = tmp_path / "bad_rules.json"
    bad_rules.write_text(
        '{"rules": [{"code": "duplicate", "scope": "exact-group", '
        '"severity": "warning", "when": true, "message": "x"}]}',
        encoding="utf-8",
    )

    with pytest.raises(ClojureRunnerError, match="уровень важности закреплён"):
        run_clojure({"rules_path": str(bad_rules), "records": [], "exact_groups": [], "fuzzy_groups": []})
