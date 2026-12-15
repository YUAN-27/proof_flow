#!/usr/bin/env python3
"""
Download official Xiaomi MiSans VF (or use a local MiSansVF.ttf) and build
local, copyright-safe (gitignored) unicode-range WOFF2 chunks for ProofFlow.

Usage:
  uv run --with fonttools --with brotli python apps/frontend/scripts/prepare-misans.py
  uv run --with fonttools --with brotli python apps/frontend/scripts/prepare-misans.py --source /path/to/MiSansVF.ttf
"""

from __future__ import annotations

import argparse
import io
import pathlib
import sys
import tempfile
import urllib.request
import zipfile

from fontTools.subset import Options, Subsetter
from fontTools.ttLib import TTFont, newTable
from fontTools.varLib.instancer import instantiateVariableFont

MISANS_URL = "https://hyperos.mi.com/font-download/MiSans.zip"

# Top-frequency everyday Chinese characters + common after-sales domain chars
# placed in chunk 0 alongside all CJK characters found in apps/frontend/src/.
CORE_EXTRA_CHARS = (
    "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你"
    "年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经"
    "法当起与好看学进种将还分此心前面又定见只主没公从但位修四型外带快户损显晓晨末"
    "机林申破耳英订赠递陈随买单收货退换款票邮寄拆封瑕疵磕碰划痕漏错补拒签揽驿顺丰"
    "客服买家卖家差好赔运费险凭证序列条码二维质保维修检测激活原装优惠满减抵扣差价"
    "理由申请审核处理记录照片视频截图包裹物流配送快递公司单号金额日期时间状态备注"
    "问题原因结果结论建议缺口证据版本确认取消提交保存编辑删除关闭开启刷新搜索筛选"
    "一二三四五六七八九十百千万亿零元角分件个次张条页"
)

# Chinese & typographic punctuation/symbols we want MiSans to render natively
# (especially quotes/dashes/ellipsis excluded from Inter's unicode-range).
CJK_PUNCTUATION = (
    "\u2014\u2018\u2019\u201c\u201d\u2026"  # — ‘ ’ “ ” …
    "\u2190\u2192\u2318"                    # ← → ⌘
    "\u3000\u3001\u3002\u3008\u3009\u300a\u300b\u300c\u300d\u300e\u300f"
    "\u3010\u3011\u3014\u3015"
    "\uff01\uff08\uff09\uff0c\uff0d\uff0e\uff1a\uff1b\uff1f\uff5e\uffe5"
)


def collect_src_cjk(src_dir: pathlib.Path) -> set[int]:
    codepoints: set[int] = set()
    for path in src_dir.rglob("*"):
        if path.suffix in (".vue", ".js", ".css"):
            for ch in path.read_text(encoding="utf-8"):
                cp = ord(ch)
                if cp >= 0x3000:
                    codepoints.add(cp)
    return codepoints


def collect_gb2312_level1() -> list[int]:
    """Return all 3,755 GB2312 Level-1 Simplified Chinese characters."""
    chars: list[int] = []
    for lead in range(0xB0, 0xD8):
        for trail in range(0xA1, 0xFF):
            if lead == 0xD7 and trail > 0xF9:
                break
            try:
                ch = bytes([lead, trail]).decode("gb2312")
            except UnicodeDecodeError:
                continue
            if len(ch) == 1:
                chars.append(ord(ch))
    return chars


def format_unicode_range(codepoints: list[int]) -> str:
    if not codepoints:
        return ""
    cps = sorted(set(codepoints))
    ranges: list[str] = []
    start = prev = cps[0]
    for cp in cps[1:]:
        if cp == prev + 1:
            prev = cp
        else:
            ranges.append(f"U+{start:X}" if start == prev else f"U+{start:X}-{prev:X}")
            start = prev = cp
    ranges.append(f"U+{start:X}" if start == prev else f"U+{start:X}-{prev:X}")
    return ", ".join(ranges)


def extract_vf_from_zip(zip_path: pathlib.Path, target_ttf: pathlib.Path) -> None:
    with zipfile.ZipFile(zip_path) as zf:
        candidates = [info for info in zf.infolist()
                      if info.filename.endswith("MiSansVF.ttf") and not info.filename.startswith("__MACOSX")]
        if not candidates:
            raise RuntimeError("MiSansVF.ttf not found inside archive")
        target_ttf.write_bytes(zf.read(candidates[0]))


def prepare_optical_vf(source_ttf: pathlib.Path) -> bytes:
    """
    Pin MiSans VF wght axis to [330, 520] (MiSans Regular..Semibold) and remap
    user-space coordinates to CSS [400, 600] via avar so MiSans matches Inter:
      CSS 400 -> MiSans Regular  (330)
      CSS 450 -> MiSans ~355     (subtle nav/control)
      CSS 500 -> MiSans Medium   (380)
      CSS 550 -> MiSans Demibold (450)
      CSS 600 -> MiSans Semibold (520)
    """
    tt = TTFont(source_ttf)
    instantiateVariableFont(tt, {"wght": (330, 330, 520)}, inplace=True)

    # Remap fvar user space from [330, 330, 520] -> [400, 400, 600]
    for axis in tt["fvar"].axes:
        if axis.axisTag == "wght":
            axis.minValue = 400.0
            axis.defaultValue = 400.0
            axis.maxValue = 600.0

    # Map normalized CSS weight [0.0..1.0] to MiSans optical delta [0.0..1.0]
    avar = newTable("avar")
    avar.segments = {
        "wght": {
            -1.0: -1.0,
            0.0: 0.0,                           # CSS 400 -> MiSans 330 (Regular)
            0.25: round((355 - 330) / 190, 4),  # CSS 450 -> MiSans 355
            0.5: round((380 - 330) / 190, 4),   # CSS 500 -> MiSans 380 (Medium)
            0.75: round((450 - 330) / 190, 4),  # CSS 550 -> MiSans 450 (Demibold)
            1.0: 1.0,                           # CSS 600 -> MiSans 520 (Semibold)
        }
    }
    tt["avar"] = avar
    tt["OS/2"].usWeightClass = 400

    # Drop named instances outside [400, 600] to avoid inconsistent fvar metadata
    tt["fvar"].instances = []

    buf = io.BytesIO()
    tt.save(buf)
    return buf.getvalue()


def build_subsets(vf_bytes: bytes, src_dir: pathlib.Path, out_dir: pathlib.Path, chunk_size: int) -> None:
    base_tt = TTFont(io.BytesIO(vf_bytes))
    available = set(base_tt.getBestCmap().keys())

    # Chunk 0: UI chrome + core punctuation + top-frequency & domain chars
    core_set = (
        collect_src_cjk(src_dir)
        | {ord(ch) for ch in CORE_EXTRA_CHARS}
        | {ord(ch) for ch in CJK_PUNCTUATION}
    ) & available

    # Remaining chunks: all other GB2312 Level-1 characters
    rest = [cp for cp in collect_gb2312_level1() if cp in available and cp not in core_set]
    chunks: list[tuple[str, list[int]]] = [("misans-core.woff2", sorted(core_set))]
    for i in range(0, len(rest), chunk_size):
        batch = rest[i:i + chunk_size]
        if len(batch) < 40 and len(chunks) > 1:
            chunks[-1][1].extend(batch)
        else:
            chunks.append((f"misans-{len(chunks):02d}.woff2", batch))

    out_dir.mkdir(parents=True, exist_ok=True)
    for stale in out_dir.glob("*.woff2"):
        stale.unlink()

    css_blocks: list[str] = [
        "/* Generated locally by scripts/prepare-misans.py — gitignored to respect MiSans license. */",
        "/* MiSans © Beijing Xiaomi Mobile Software Co., Ltd. https://hyperos.mi.com/font */",
        "",
    ]

    total_bytes = 0
    total_glyphs = 0
    for filename, cps in chunks:
        tt = TTFont(io.BytesIO(vf_bytes))
        options = Options()
        options.flavor = "woff2"
        options.layout_features = ["*"]
        options.name_IDs = [0, 1, 2, 4, 5, 6, 13, 14]
        options.drop_tables = ["DSIG", "STAT"]
        subsetter = Subsetter(options=options)
        subsetter.populate(unicodes=cps)
        subsetter.subset(tt)
        actual_cps = sorted(set(tt.getBestCmap().keys()) & set(cps))
        target = out_dir / filename
        tt.save(target)
        size = target.stat().st_size
        total_bytes += size
        total_glyphs += len(actual_cps)
        css_blocks.append(
            "@font-face {\n"
            '  font-family: "MiSans";\n'
            "  font-style: normal;\n"
            "  font-weight: 400 600;\n"
            "  font-display: swap;\n"
            f'  src: url("./{filename}") format("woff2");\n'
            f"  unicode-range: {format_unicode_range(actual_cps)};\n"
            "}\n"
        )
        print(f"  {filename:18s}  {len(actual_cps):4d} chars  {size / 1024:6.1f} KiB")

    (out_dir / "misans.css").write_text("\n".join(css_blocks), encoding="utf-8")
    print(f"Done: {len(chunks)} chunks, {total_glyphs} unique CJK chars/punctuation, {total_bytes / 1024:.1f} KiB total.")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build local MiSans VF WOFF2 subsets for ProofFlow.")
    parser.add_argument("--source", type=pathlib.Path, help="Local path to MiSansVF.ttf or MiSans.zip")
    parser.add_argument("--chunk-size", type=int, default=160, help="Glyphs per secondary WOFF2 chunk (default: 160)")
    args = parser.parse_args()

    frontend_dir = pathlib.Path(__file__).resolve().parent.parent
    src_dir = frontend_dir / "src"
    out_dir = src_dir / "ui" / "fonts" / "misans"

    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = pathlib.Path(tmp)
        if args.source:
            source = args.source.resolve()
            if not source.exists():
                print(f"Source file not found: {source}", file=sys.stderr)
                return 1
            if source.suffix.lower() == ".zip":
                vf_ttf = tmp_dir / "MiSansVF.ttf"
                extract_vf_from_zip(source, vf_ttf)
            else:
                vf_ttf = source
        else:
            zip_path = tmp_dir / "MiSans.zip"
            print(f"Downloading {MISANS_URL} ...")
            urllib.request.urlretrieve(MISANS_URL, zip_path)
            vf_ttf = tmp_dir / "MiSansVF.ttf"
            extract_vf_from_zip(zip_path, vf_ttf)

        print("Instancing MiSans VF wght [330..520] -> CSS [400..600] ...")
        vf_bytes = prepare_optical_vf(vf_ttf)
        print(f"Building WOFF2 subsets into {out_dir} ...")
        build_subsets(vf_bytes, src_dir, out_dir, args.chunk_size)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
