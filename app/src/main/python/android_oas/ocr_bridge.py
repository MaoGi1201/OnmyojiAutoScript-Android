"""RapidOCR bridge for the Java vision stack (``识别画面文字`` tool, DailyTasks, DungeonTask).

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


def _decode(png_base64):
    raw = base64.b64decode(png_base64)
    image = cv2.imdecode(np.frombuffer(raw, dtype=np.uint8), cv2.IMREAD_COLOR)
    if image is None:
        raise ValueError('PNG 解码失败')
    return image


def _corners(box):
    return [[float(point[0]), float(point[1])] for point in np.asarray(box).reshape(-1, 2)[:4]]


def boxes(png_base64):
    """Detect + recognise every text line, ordered top-to-bottom / left-to-right."""
    result = _engine()(_decode(png_base64))
    texts = getattr(result, 'txts', None) or []
    scores = getattr(result, 'scores', None) or []
    raw_boxes = getattr(result, 'boxes', None)
    if raw_boxes is None:
        raw_boxes = []
    payload = []
    for index, box in enumerate(raw_boxes):
        text = str(texts[index]) if index < len(texts) else ''
        score = float(scores[index]) if index < len(scores) else 0.0
        payload.append(dict(text=text, score=score, corners=_corners(box)))
    payload.sort(key=lambda item: (min(point[1] for point in item['corners']),
                                   min(point[0] for point in item['corners'])))
    return json.dumps(payload, ensure_ascii=False)


def line(png_base64):
    """Recognise a single already-cropped line (no detection)."""
    image = _decode(png_base64)
    result = _engine()(image, use_det=False, use_cls=False, use_rec=True)
    texts = getattr(result, 'txts', None) or []
    scores = getattr(result, 'scores', None) or []
    text = str(texts[0]) if texts else ''
    score = float(scores[0]) if scores else 0.0
    return json.dumps(dict(text=text, score=score), ensure_ascii=False)
