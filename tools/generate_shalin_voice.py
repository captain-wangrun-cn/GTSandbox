#!/usr/bin/env python3
"""
沙林（Shalin）Fish Audio D4c 日配批量生成与 Minecraft Mono OGG 转码工具。

功能：
1. 读取 tools/shalin_voice_lines_ja.json（47 条定稿日文语音原文，含 36 条互动台词 + 11 条情绪短语音），
   并与 assets/gtsandbox/sounds.json 严格 1:1 校验。
2. 调用 Fish Audio REST API（POST https://api.fish.audio/v1/tts）生成母带 WAV，
   自动执行定版 D4c 丝绒甜幼调音链（+1.35 半音、280Hz 奶糯暖底、去鼻音/齿音、10.5k 气声、
   -16 LUFS 响度统一、首尾静音裁剪）并转为 Minecraft 3D 空间声学引擎必需的单声道 44.1kHz OGG Vorbis。
3. 支持断点续传、2 线程并发加速、单句重抽（--only <子串> --overwrite）以及离线转码（--convert-dir）。
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Tuple

FISH_TTS_ENDPOINT = "https://api.fish.audio/v1/tts"
REPO_ROOT = Path(__file__).resolve().parent.parent
JA_SCRIPT_JSON = REPO_ROOT / "tools/shalin_voice_lines_ja.json"
SOUNDS_JSON = REPO_ROOT / "src/main/resources/assets/gtsandbox/sounds.json"
SOUNDS_OUTPUT_ROOT = REPO_ROOT / "src/main/resources/assets/gtsandbox/sounds"

FISH_MODEL_URL_RE = re.compile(r"(?:^|/)([0-9a-fA-F]{24,64})(?:/|\?|$)")
TAG_STRIP_RE = re.compile(r"\[[a-zA-Z0-9_\- ]+\]\s*")

# 定版 D4c 丝绒甜幼调音链（+1.35 半音，完美适配 GiantessAcousticEngine 10x 巨娘降调）
AUDIO_PROFILES: Dict[str, str] = {
    "d4c": (
        "asetrate=44100*1.0811,aresample=44100,atempo=0.9250,"
        "highpass=f=90,"
        "equalizer=f=280:t=q:w=1.1:g=2.2,"
        "equalizer=f=1200:t=q:w=1.4:g=-1.4,"
        "equalizer=f=4500:t=q:w=1.5:g=-2.0,"
        "equalizer=f=7000:t=q:w=2.2:g=-2.4,"
        "highshelf=f=10500:g=1.0,"
        "acompressor=threshold=-21dB:ratio=2.0:attack=12:release=160:makeup=1.2,"
        "loudnorm=I=-16:TP=-1.5:LRA=10,"
        "silenceremove=start_periods=1:start_threshold=-50dB:"
        "stop_periods=-1:stop_duration=0.25:stop_threshold=-50dB"
    ),
    "raw": (
        "loudnorm=I=-16:TP=-1.5:LRA=11,"
        "silenceremove=start_periods=1:start_threshold=-50dB:"
        "stop_periods=-1:stop_duration=0.25:stop_threshold=-50dB"
    ),
}

SAMPLE_CLIP_IDS = {"dialogue/grab_hold_02", "voice/surprise_01"}


@dataclass(frozen=True)
class VoiceClip:
    clip_id: str      # 例如 dialogue/grab_hold_01 或 voice/surprise_01
    tts_text: str     # 含 Fish Audio 情绪标签的日文原文

    @property
    def output_ogg(self) -> Path:
        return SOUNDS_OUTPUT_ROOT / "shalin" / f"{self.clip_id}.ogg"

    def render_text(self, use_emotion_tags: bool) -> str:
        if use_emotion_tags:
            return self.tts_text
        return TAG_STRIP_RE.sub("", self.tts_text).strip()


def normalize_reference_id(raw: str) -> str:
    """兼容直接粘贴 Fish Audio 音色网页链接（自动提取 Model ID）或纯 ID。"""
    cleaned = raw.strip()
    if not cleaned:
        return ""
    if cleaned.startswith("http://") or cleaned.startswith("https://") or "/" in cleaned:
        match = FISH_MODEL_URL_RE.search(cleaned)
        if match:
            return match.group(1)
    return cleaned


def load_all_clips() -> List[VoiceClip]:
    if not JA_SCRIPT_JSON.is_file():
        raise FileNotFoundError(f"找不到日文语音台本文件: {JA_SCRIPT_JSON}")
    data = json.loads(JA_SCRIPT_JSON.read_text(encoding="utf-8"))
    clips_map = data.get("clips", {})
    return [VoiceClip(clip_id=cid, tts_text=text) for cid, text in clips_map.items()]


def validate_against_sounds_json(clips: List[VoiceClip]) -> Tuple[List[str], List[str]]:
    """校验脚本生成的目标路径与 assets/gtsandbox/sounds.json 是否完全一致。"""
    if not SOUNDS_JSON.is_file():
        return [f"缺失 {SOUNDS_JSON}"], []

    sounds_data = json.loads(SOUNDS_JSON.read_text(encoding="utf-8"))
    declared_paths = set()
    for event_obj in sounds_data.values():
        for entry in event_obj.get("sounds", []):
            sound_name = entry["name"] if isinstance(entry, dict) else entry
            if sound_name.startswith("gtsandbox:shalin/"):
                declared_paths.add(sound_name[len("gtsandbox:shalin/"):])

    script_paths = {c.clip_id for c in clips}
    missing_in_script = sorted(declared_paths - script_paths)
    missing_in_json = sorted(script_paths - declared_paths)
    return missing_in_script, missing_in_json


def find_ffmpeg(explicit_path: Optional[str]) -> Optional[str]:
    if explicit_path:
        return explicit_path if Path(explicit_path).is_file() else None
    in_path = shutil.which("ffmpeg")
    if in_path:
        return in_path
    try:
        import imageio_ffmpeg  # type: ignore

        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return None


def convert_to_minecraft_ogg(ffmpeg_bin: str, src_audio: Path, dst_ogg: Path, profile: str) -> None:
    """应用定版调音链并转为单声道 44.1kHz OGG Vorbis。"""
    dst_ogg.parent.mkdir(parents=True, exist_ok=True)
    audio_filter = AUDIO_PROFILES[profile]
    cmd = [
        ffmpeg_bin,
        "-y",
        "-i", str(src_audio),
        "-ac", "1",
        "-ar", "44100",
        "-af", audio_filter,
        "-c:a", "libvorbis",
        "-q:a", "4",
        str(dst_ogg),
    ]
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0:
        raise RuntimeError(f"ffmpeg 转码失败 ({src_audio.name}):\n{proc.stderr.strip()}")


def call_fish_audio_tts(
    api_key: str,
    text: str,
    model: str,
    reference_id: Optional[str],
    timeout_sec: int,
) -> bytes:
    payload: Dict[str, object] = {
        "text": text,
        "format": "wav",
    }
    if reference_id:
        payload["reference_id"] = reference_id

    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    headers = {
        "Authorization": f"Bearer {api_key}",
        "Content-Type": "application/json",
        "model": model,
        "User-Agent": "GTSandbox-ShalinVoiceGen/2.0",
    }

    last_err: Optional[Exception] = None
    for attempt in range(1, 5):
        req = urllib.request.Request(FISH_TTS_ENDPOINT, data=body, headers=headers, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=timeout_sec) as resp:
                return resp.read()
        except urllib.error.HTTPError as err:
            err_body = err.read().decode("utf-8", errors="replace")
            if err.code in (429, 500, 502, 503, 504) and attempt < 4:
                wait = attempt * 3.0
                print(f"  [重试 {attempt}/4] HTTP {err.code}，等待 {wait:.0f}s ...", file=sys.stderr, flush=True)
                time.sleep(wait)
                last_err = RuntimeError(f"HTTP {err.code}: {err_body}")
                continue
            raise RuntimeError(f"Fish Audio API 错误 HTTP {err.code}: {err_body}") from err
        except Exception as err:
            if attempt < 4:
                wait = attempt * 3.0
                print(f"  [重试 {attempt}/4] 网络异常: {err}，等待 {wait:.0f}s ...", file=sys.stderr, flush=True)
                time.sleep(wait)
                last_err = err
                continue
            raise RuntimeError(f"Fish Audio API 请求失败: {err}") from err
    raise RuntimeError(f"Fish Audio API 连续失败: {last_err}")


def handle_convert_dir(ffmpeg_bin: str, source_dir: Path, clips: List[VoiceClip], profile: str, overwrite: bool) -> int:
    clip_by_stem = {Path(c.clip_id).name: c for c in clips}
    matched = 0
    for audio_file in sorted(source_dir.rglob("*")):
        if audio_file.suffix.lower() not in (".wav", ".mp3", ".flac", ".ogg", ".m4a"):
            continue
        clip = clip_by_stem.get(audio_file.stem)
        if clip is None:
            print(f"[跳过] 未匹配到沙林语音条目: {audio_file.name}")
            continue
        if clip.output_ogg.exists() and not overwrite:
            print(f"[已存在] {clip.clip_id}.ogg（如需覆盖请加 --overwrite）")
            continue
        convert_to_minecraft_ogg(ffmpeg_bin, audio_file, clip.output_ogg, profile)
        print(f"[转码完成] {audio_file.name} -> {clip.output_ogg.relative_to(REPO_ROOT)}")
        matched += 1
    print(f"完成，共转码 {matched} 个音频文件。")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="沙林 Fish Audio D4c 日配批量生成与 Mono OGG 转码工具")
    parser.add_argument("--reference-id", default=os.environ.get("FISH_REFERENCE_ID", ""),
                        help="Fish Audio 音色 reference_id 或网页链接")
    parser.add_argument("--model", default="s3-pro-free",
                        help="Fish Audio 模型名（默认 s3-pro-free，付费旗舰可用 s3-pro）")
    parser.add_argument("--profile", choices=sorted(AUDIO_PROFILES.keys()), default="d4c",
                        help="后期调音配方（默认 d4c 丝绒甜幼链）")
    parser.add_argument("--no-emotion-tags", action="store_true", help="禁用内联情绪标签（仅发送纯文本）")
    parser.add_argument("--list-only", action="store_true", help="仅列出全部 47 条清单并校验 sounds.json")
    parser.add_argument("--test-sample", action="store_true", help="仅生成 2 条样音试听")
    parser.add_argument("--only", default="", help="仅处理 clip_id 包含该子串的条目（如 place_down_04）")
    parser.add_argument("--overwrite", action="store_true", help="覆盖已存在的 .ogg 文件")
    parser.add_argument("--workers", type=int, default=2, help="并发请求线程数（默认 2）")
    parser.add_argument("--timeout", type=int, default=90, help="单次请求超时秒数（默认 90s）")
    parser.add_argument("--ffmpeg", default="", help="显式指定 ffmpeg 可执行文件路径")
    parser.add_argument("--keep-raw-dir", default="", help="可选：额外保留未压缩原始 WAV 到该目录")
    parser.add_argument("--convert-dir", default="", help="离线模式：仅将指定目录音频批量转码为 Mono OGG")
    args = parser.parse_args()

    clips = load_all_clips()
    missing_in_script, missing_in_json = validate_against_sounds_json(clips)
    if missing_in_script or missing_in_json:
        print("[警告] sounds.json 与配音清单存在差异：", file=sys.stderr)
        if missing_in_script:
            print(f"  sounds.json 多出: {missing_in_script}", file=sys.stderr)
        if missing_in_json:
            print(f"  清单多出: {missing_in_json}", file=sys.stderr)
        return 1

    use_tags = not args.no_emotion_tags

    if args.list_only:
        total_bytes = 0
        existing = 0
        for idx, clip in enumerate(clips, start=1):
            tts_text = clip.render_text(use_tags)
            total_bytes += len(tts_text.encode("utf-8"))
            mark = "OK" if clip.output_ogg.exists() else "--"
            if clip.output_ogg.exists():
                existing += 1
            print(f"{idx:02d}. [{mark}] {clip.clip_id:<26} | {tts_text}")
        print("-" * 76)
        print(f"校验通过：共 {len(clips)} 条日配语音（已生成 {existing} 条），UTF-8 总计 {total_bytes} 字节。")
        return 0

    ffmpeg_bin = find_ffmpeg(args.ffmpeg or None)
    if not ffmpeg_bin:
        print("[错误] 未检测到 ffmpeg，请先运行: pip install imageio-ffmpeg", file=sys.stderr)
        return 2

    if args.convert_dir:
        return handle_convert_dir(ffmpeg_bin, Path(args.convert_dir), clips, args.profile, args.overwrite)

    api_key = os.environ.get("FISH_API_KEY", "").strip()
    if not api_key:
        print("[错误] 未检测到环境变量 FISH_API_KEY。", file=sys.stderr)
        return 2

    selected = clips
    if args.test_sample:
        selected = [c for c in clips if c.clip_id in SAMPLE_CLIP_IDS]
    elif args.only:
        selected = [c for c in clips if args.only in c.clip_id]

    if not selected:
        print(f"[提示] 没有匹配到任何语音条目（--only={args.only!r}）。")
        return 0

    raw_dir = Path(args.keep_raw_dir) if args.keep_raw_dir else None
    if raw_dir:
        raw_dir.mkdir(parents=True, exist_ok=True)

    reference_id = normalize_reference_id(args.reference_id)
    workers = max(1, min(4, args.workers))
    print(f"准备生成 {len(selected)} 条沙林日配 | 模型: {args.model} | 调音: {args.profile} | 并发: {workers}", flush=True)

    to_generate: List[VoiceClip] = []
    skipped = 0
    for clip in selected:
        if clip.output_ogg.exists() and not args.overwrite:
            skipped += 1
        else:
            to_generate.append(clip)

    if skipped:
        print(f"跳过已存在文件: {skipped} 条", flush=True)

    generated = 0
    failed: List[str] = []
    with tempfile.TemporaryDirectory(prefix="shalin_d4c_") as tmp_dir:
        tmp_root = Path(tmp_dir)

        def run_one(idx_clip: Tuple[int, VoiceClip]) -> Tuple[str, float]:
            idx, clip = idx_clip
            tts_text = clip.render_text(use_tags)
            wav_bytes = call_fish_audio_tts(
                api_key=api_key,
                text=tts_text,
                model=args.model,
                reference_id=reference_id or None,
                timeout_sec=args.timeout,
            )
            wav_path = (raw_dir / f"{clip.clip_id.replace('/', '_')}.wav") if raw_dir else (tmp_root / f"{idx}.wav")
            wav_path.write_bytes(wav_bytes)
            convert_to_minecraft_ogg(ffmpeg_bin, wav_path, clip.output_ogg, args.profile)
            return clip.clip_id, clip.output_ogg.stat().st_size / 1024.0

        with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
            future_map = {pool.submit(run_one, (i, c)): c for i, c in enumerate(to_generate, start=1)}
            for fut in concurrent.futures.as_completed(future_map):
                clip = future_map[fut]
                try:
                    cid, size_kb = fut.result()
                    generated += 1
                    print(f"[{generated:02d}/{len(to_generate):02d}] 完成 {cid}.ogg ({size_kb:.1f} KB)", flush=True)
                except Exception as exc:
                    failed.append(f"{clip.clip_id}: {exc}")
                    print(f"[失败] {clip.clip_id}: {exc}", file=sys.stderr, flush=True)

    print("-" * 76, flush=True)
    print(f"全部结束：新生成 {generated} 条，跳过 {skipped} 条，失败 {len(failed)} 条。", flush=True)
    if failed:
        for item in failed:
            print(f"  - {item}", file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
