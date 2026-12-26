"""Двухшаговая автоочистка записей и запись очищенного CSV-файла."""

from __future__ import annotations

import csv
from collections.abc import Sequence
from pathlib import Path
from typing import Any

from checker.csv_io import Dataset, Record


class CleanerError(RuntimeError):
    """Ошибка записи очищенного CSV-файла."""


def clean_records(
    dataset: Dataset,
    issues: Sequence[dict[str, Any]],
) -> list[Record]:
    """Выполняет двухшаговую очистку записей по списку замечаний.

    Шаг 1: удаляются записи с замечаниями уровня error к отдельной записи.
    Шаг 2: в группах повторов уровня error среди оставшихся после шага 1
    сохраняется первая запись (с наименьшим номером), остальные удаляются.
    """
    removed_step1: set[int] = set()
    for issue in issues:
        if issue.get("scope") == "record" and issue.get("severity") == "error":
            for rid in issue.get("row_ids") or []:
                removed_step1.add(int(rid))

    removed_step2: set[int] = set()
    for issue in issues:
        if (
            issue.get("scope") in ("exact-group", "fuzzy-group")
            and issue.get("severity") == "error"
        ):
            valid_ids = sorted(
                int(rid)
                for rid in (issue.get("row_ids") or [])
                if int(rid) not in removed_step1
            )
            if len(valid_ids) > 1:
                removed_step2.update(valid_ids[1:])

    removed = removed_step1 | removed_step2
    return [rec for rec in dataset.records if rec.id not in removed]


def write_cleaned_csv(
    path: str | Path,
    header: Sequence[str],
    records: Sequence[Record],
) -> None:
    """Записывает очищенный CSV в UTF-8: все исходные колонки, сырые строки и исходный порядок."""
    out_path = Path(path)
    try:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        with out_path.open("w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, delimiter=",", lineterminator="\n")
            writer.writerow(header)
            for rec in records:
                writer.writerow(rec.raw_row)
    except OSError as exc:
        raise CleanerError(f"Не удалось записать очищенный CSV '{out_path}': {exc}") from exc
