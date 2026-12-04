#!/usr/bin/env python3
"""Adds the areas in navpath/added/*.csv to a copy of upstream's map. A tile upstream already has keeps upstream's row."""
import csv
import glob
import os
import sqlite3
import sys


def main():
    map_db, added_dir = sys.argv[1], sys.argv[2]
    files = sorted(glob.glob(os.path.join(added_dir, "*.csv")))
    db = sqlite3.connect(map_db)
    try:
        for path in files:
            with open(path, newline="") as f:
                rows = [(int(r["x"]), int(r["y"]), int(r["plane"]), int(r["walk_mask"]), int(r["RegionID"])) for r in csv.DictReader(f)]
            before = db.total_changes
            db.executemany("INSERT OR IGNORE INTO tiles (x, y, plane, walk_mask, RegionID) VALUES (?, ?, ?, ?, ?)", rows)
            print(f"{os.path.basename(path)}: {db.total_changes - before} of {len(rows)} tiles added")
        db.commit()
    finally:
        db.close()


if __name__ == "__main__":
    main()
