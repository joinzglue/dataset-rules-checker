"""Сортировка замечаний, запись CSV-отчёта и форматирование сводки."""

from __future__ import annotations

import csv
from collections import Counter
from collections.abc import Sequence
from pathlib import Path
from typing import Any

from checker.csv_io import Record


class ReportError(RuntimeError):
    """Ошибка записи файла отчёта."""


def _issue_sort_key(issue: dict[str, Any]) -> tuple[int, int, str, str, str]:
    row_ids = issue.get("row_ids") or []
    code = str(issue.get("code", ""))
    message = str(issue.get("message", ""))
    if issue.get("scope") == "dataset" or not row_ids:
        return (1, 0, code, str(issue.get("class", "")), message)
    return (0, min(int(rid) for rid in row_ids), code, message, "")


def sort_issues(issues: Sequence[dict[str, Any]]) -> list[dict[str, Any]]:
    """Сортирует замечания: сначала по минимальному номеру записи, коду и тексту; датасет — в конце."""
    return sorted(issues, key=_issue_sort_key)


def write_report(path: str | Path, issues: Sequence[dict[str, Any]]) -> None:
    """Записывает отсортированный CSV-отчёт в кодировке UTF-8."""
    out_path = Path(path)
    ordered = sort_issues(issues)
    try:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        with out_path.open("w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, delimiter=",", lineterminator="\n")
            writer.writerow(["code", "severity", "row_ids", "message"])
            for issue in ordered:
                row_ids = issue.get("row_ids") or []
                row_ids_str = "|".join(str(rid) for rid in row_ids)
                writer.writerow([
                    issue.get("code", ""),
                    issue.get("severity", ""),
                    row_ids_str,
                    issue.get("message", ""),
                ])
    except OSError as exc:
        raise ReportError(f"Не удалось записать отчёт '{out_path}': {exc}") from exc


def _format_count_share(count: int, total: int) -> str:
    share = (100.0 * count / total) if total > 0 else 0.0
    share_str = f"{share:.1f}".replace(".", ",")
    return f"{count} ({share_str} %)"


def _format_table(headers: list[str], rows: list[list[str]], footer: list[str] | None = None) -> list[str]:
    all_rows = [headers, *rows] + ([footer] if footer is not None else [])
    widths = [max(len(row[i]) for row in all_rows) for i in range(len(headers))]

    def fmt(row: list[str]) -> str:
        return " | ".join(cell.ljust(widths[i]) for i, cell in enumerate(row))

    sep = "-+-".join("-" * w for w in widths)
    lines = [fmt(headers), sep, *(fmt(r) for r in rows)]
    if footer is not None:
        lines.extend([sep, fmt(footer)])
    return lines


def format_summary(
    stats: dict[str, Any],
    classes: Sequence[str] | None = None,
    cleaned_records: Sequence[Record] | None = None,
) -> str:
    """Формирует текстовую сводку по набору данных (до и, при наличии, после очистки) и замечаниям."""
    total = int(stats.get("total", 0))
    label_counts: dict[str, int] = dict(stats.get("label_counts") or {})
    issue_counts: dict[str, int] = dict(stats.get("issue_counts") or {})

    with_clean = cleaned_records is not None
    cleaned_total = len(cleaned_records) if cleaned_records is not None else 0
    cleaned_counts: Counter[str] = (
        Counter(rec.label for rec in cleaned_records)
        if cleaned_records is not None
        else Counter()
    )

    class_rows: list[list[str]] = []
    if classes is not None:
        allowed = set(classes)
        for cls in classes:
            row = [cls, _format_count_share(int(label_counts.get(cls, 0)), total)]
            if with_clean:
                row.append(_format_count_share(cleaned_counts.get(cls, 0), cleaned_total))
            class_rows.append(row)
        invalid_before = sum(int(cnt) for lbl, cnt in label_counts.items() if lbl not in allowed)
        invalid_row = ["invalid", _format_count_share(invalid_before, total)]
        if with_clean:
            invalid_after = sum(cnt for lbl, cnt in cleaned_counts.items() if lbl not in allowed)
            invalid_row.append(_format_count_share(invalid_after, cleaned_total))
        class_rows.append(invalid_row)
    else:
        all_labels = sorted(set(label_counts) | set(cleaned_counts))
        for lbl in all_labels:
            display = lbl if lbl != "" else "(пусто)"
            row = [display, _format_count_share(int(label_counts.get(lbl, 0)), total)]
            if with_clean:
                row.append(_format_count_share(cleaned_counts.get(lbl, 0), cleaned_total))
            class_rows.append(row)

    headers = ["Класс", "До очистки"] + (["После очистки"] if with_clean else [])
    footer = ["Всего записей", str(total)] + ([str(cleaned_total)] if with_clean else [])

    lines = ["Сводка по датасету"]
    lines.extend(_format_table(headers, class_rows, footer))
    lines.append("* Проценты указаны от общего числа записей.")
    lines.append("")

    issue_rows = [[code, str(int(issue_counts[code]))] for code in sorted(issue_counts)]
    total_issues = sum(int(v) for v in issue_counts.values())
    lines.extend(_format_table(["Замечания по кодам", "Количество"], issue_rows, ["Всего", str(total_issues)]))
    return "\n".join(lines)
