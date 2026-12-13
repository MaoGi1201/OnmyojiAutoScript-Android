"""RapidOCR bridge for the Java side (``识别画面文字`` tool and TextDetector).

The Java side used to ship its own PaddleOCR copies (v3 det / v2 rec + 6623-char Chinese
dict). Those models are gone now: everything goes through the same RapidOCR + PP-OCRv6
pipeline as the engine, so a JP screen is read the same way in both places.
"""
import base64
import json

import cv2
import numpy as np

_system = None
_params = {}


def init(params_json):
    """Called once by the Java bridge with the model paths it resolved from the snapshot."""
    global _params
    _params = json.loads(params_json or '{}')
    return 'ok'


def _engine():
    global _system
    if _system is not None:
        return _system
    import rapidocr
    base = rapidocr.RapidOCR
    if not getattr(base, '_oasa_bridge_patched', False):
        class _BridgeRapidOCR(base):
            _oasa_bridge_patched = True

            def __init__(self, config_path=None, params=None, **kwargs):
                merged = dict(_params)
                if params:
                    merged.update(params)
                super().__init__(config_path=config_path, params=merged, **kwargs)

        rapidocr.RapidOCR = _BridgeRapidOCR
    _system = rapidocr.RapidOCR(params={})
    return _system


def _decode(raw, width=0, height=0):
    """Image from the :vision process.

    Raw RGB (width * height * 3 bytes) whenever a size is given: that is the normal
    path and it skips PNG in both directions. PNG bytes, or a base64 string from an
    older caller, still work when no size is passed.
    """
    if isinstance(raw, str):
        raw = base64.b64decode(raw)
    data = bytes(raw)
    if width > 0 and height > 0 and len(data) >= width * height * 3:
        rgb = np.frombuffer(data, dtype=np.uint8)[:width * height * 3].reshape(height, width, 3)
        return cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR)
    image = cv2.imdecode(np.frombuffer(data, dtype=np.uint8), cv2.IMREAD_COLOR)
    if image is None:
        raise ValueError('图像解码失败')
    return image


def _corners(box, scale=1.0):
    points = np.asarray(box).reshape(-1, 2)[:4] / scale
    return [[float(point[0]), float(point[1])] for point in points]


# DB 对短边过小的图分不出行，和引擎侧 module/ocr/ppocr.py 保持同一套放大规则。
DET_MIN_SHORT_SIDE = 128


def _det_scale(image):
    short_side = min(image.shape[:2])
    return 1.0 if short_side >= DET_MIN_SHORT_SIDE else DET_MIN_SHORT_SIDE / short_side


def boxes(raw, width=0, height=0):
    """Detect + recognise every text line, ordered top-to-bottom / left-to-right."""
    image = _decode(raw, width, height)
    scale = _det_scale(image)
    scaled = image
    if scale > 1.0:
        scaled = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_LINEAR)
    # use_det/use_cls/use_rec 会持久化到 RapidOCR 实例上，每次都必须显式传，
    # 否则先跑过 line()（use_det=False）之后 boxes() 就再也不做检测了。
    result = _engine()(scaled, use_det=True, use_cls=True, use_rec=True, text_score=0.5)
    texts = getattr(result, 'txts', None) or []
    scores = getattr(result, 'scores', None) or []
    raw_boxes = getattr(result, 'boxes', None)
    if raw_boxes is None:
        raw_boxes = []
    payload = []
    for index, box in enumerate(raw_boxes):
        text = str(texts[index]) if index < len(texts) else ''
        score = float(scores[index]) if index < len(scores) else 0.0
        payload.append(dict(text=text, score=score, corners=_corners(box, scale)))
    payload.sort(key=lambda item: (min(point[1] for point in item['corners']),
                                   min(point[0] for point in item['corners'])))
    return json.dumps(payload, ensure_ascii=False)


def line(raw, width=0, height=0):
    """Recognise a single already-cropped line (no detection)."""
    image = _decode(raw, width, height)
    # 同理显式关掉检测/方向分类，避免污染后续 boxes() 的调用。
    result = _engine()(image, use_det=False, use_cls=False, use_rec=True)
    texts = getattr(result, 'txts', None) or []
    scores = getattr(result, 'scores', None) or []
    text = str(texts[0]) if texts else ''
    score = float(scores[0]) if scores else 0.0
    return json.dumps(dict(text=text, score=score), ensure_ascii=False)
