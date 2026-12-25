"""Запуск Clojure-модуля проверки правил через временные JSON-файлы в UTF-8."""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Any


class ClojureRunnerError(RuntimeError):
    """Ошибка запуска или выполнения модуля Clojure."""


def default_clojure_dir() -> Path:
    """Возвращает путь к каталогу clojure/ (с учётом переменной CHECKER_CLOJURE_DIR)."""
    env_dir = os.environ.get("CHECKER_CLOJURE_DIR")
    if env_dir:
        return Path(env_dir).resolve()
    return Path(__file__).resolve().parents[2] / "clojure"


def _ps_quote(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def build_clojure_command(request_path: Path, response_path: Path) -> list[str]:
    """Подбирает кроссплатформенную команду запуска `clojure -M:run`."""
    clojure_bin = shutil.which("clojure")
    if clojure_bin:
        return [clojure_bin, "-M:run", str(request_path), str(response_path)]

    if sys.platform == "win32":
        shell = shutil.which("pwsh") or shutil.which("powershell")
        if shell:
            cmd = (
                "[Console]::OutputEncoding = [Text.Encoding]::UTF8; "
                f"clojure -M:run {_ps_quote(str(request_path))} {_ps_quote(str(response_path))}"
            )
            return [shell, "-NoProfile", "-Command", cmd]

    raise ClojureRunnerError(
        "Не удалось найти Clojure CLI (проверьте, что 'clojure' установлен и доступен в PATH)."
    )


def run_clojure(
    request: dict[str, Any],
    *,
    clojure_dir: str | Path | None = None,
    timeout: float = 120.0,
) -> dict[str, Any]:
    """Передаёт запрос модулю Clojure и возвращает разобранный JSON-ответ."""
    work_dir = Path(clojure_dir).resolve() if clojure_dir is not None else default_clojure_dir()
    if not (work_dir / "deps.edn").is_file():
        raise ClojureRunnerError(
            f"В каталоге '{work_dir}' не найден файл deps.edn модуля Clojure."
        )

    payload = dict(request)
    rules_path = payload.get("rules_path")
    if not isinstance(rules_path, str) or not rules_path.strip():
        raise ClojureRunnerError("В запросе не указан путь к файлу правил ('rules_path').")
    payload["rules_path"] = str(Path(rules_path).resolve())

    with tempfile.TemporaryDirectory(prefix="dataset-checker-") as tmp_dir:
        tmp_path = Path(tmp_dir)
        req_file = tmp_path / "request.json"
        resp_file = tmp_path / "response.json"

        req_file.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
        command = build_clojure_command(req_file, resp_file)

        try:
            proc = subprocess.run(
                command,
                cwd=work_dir,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=timeout,
            )
        except subprocess.TimeoutExpired as exc:
            raise ClojureRunnerError(
                f"Превышено время ожидания модуля Clojure ({timeout:g} с)."
            ) from exc
        except OSError as exc:
            raise ClojureRunnerError(f"Не удалось запустить модуль Clojure: {exc}") from exc

        if proc.returncode != 0:
            details = proc.stderr.strip() or proc.stdout.strip() or f"код завершения {proc.returncode}"
            raise ClojureRunnerError(f"Ошибка модуля Clojure: {details}")

        if not resp_file.is_file():
            raise ClojureRunnerError("Модуль Clojure завершился без создания файла ответа.")

        try:
            response = json.loads(resp_file.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise ClojureRunnerError(f"Не удалось разобрать JSON-ответ модуля Clojure: {exc}") from exc

    if not isinstance(response, dict) or not {"classes", "issues", "stats"}.issubset(response):
        raise ClojureRunnerError("Ответ модуля Clojure не соответствует ожидаемому формату.")

    return response
