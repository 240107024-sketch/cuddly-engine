"""Regenerate the bundled sample from UCI's original Online Retail workbook."""
import collections
import csv
import re
import sys
from pathlib import Path

from openpyxl import load_workbook


def main(workbook, output):
    sheet = load_workbook(workbook, read_only=True, data_only=True).active
    rows = sheet.iter_rows(min_row=2, values_only=True)
    candidates = collections.Counter()
    retained = []
    for number, (invoice, sku, description, quantity, date, price, _, country) in enumerate(rows, 2):
        sku = str(sku).upper()
        invoice = str(invoice).upper()
        if not (
            re.fullmatch(r"[0-9]{5}[A-Z]{0,2}", sku)
            and isinstance(description, str) and description.strip()
            and isinstance(price, (int, float)) and price > 0 and date and country
            and isinstance(quantity, int) and quantity
        ):
            continue
        if re.fullmatch(r"[0-9]{6}", invoice) and quantity > 0:
            candidates[sku] += 1
            kind = "INVOICE"
        elif re.fullmatch(r"C[0-9]{6}", invoice) and quantity < 0:
            kind = "CANCELLATION"
        else:
            continue
        name = " ".join(description.split())
        retained.append((f"UCI-{number}", date.date().isoformat(), sku, country, kind, abs(quantity), "", name))

    selected = {sku for sku, _ in candidates.most_common(24)}
    names = {}
    activity = []
    for *event, name in retained:
        sku = event[2]
        if sku in selected:
            names.setdefault(sku, name)
            activity.append(event)

    output.mkdir(parents=True, exist_ok=True)
    with (output / "uci-products.csv").open("w", newline="", encoding="utf-8") as file:
        writer = csv.writer(file)
        writer.writerow(["sku", "name"])
        writer.writerows(sorted(names.items()))
    with (output / "uci-activity.csv").open("w", newline="", encoding="utf-8") as file:
        writer = csv.writer(file)
        writer.writerow(["id", "date", "sku", "zone", "type", "quantity", "purchase_id"])
        writer.writerows(activity)
    print(f"{len(names)} products, {len(activity)} operations")


if __name__ == "__main__":
    main(sys.argv[1], Path(sys.argv[2]))
