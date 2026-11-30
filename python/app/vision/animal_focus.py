"""Conservative animal masking shared by the SAM 3 focus profile (sam3_focus).

A passed geometry check is not an anatomical completeness guarantee. Ambiguous
or suspect masks retain the full image; inference/configuration failures surface.
"""
from dataclasses import dataclass
import math

from PIL import Image, ImageOps

from app.settings import VisionSettings

BACKGROUND = (124, 116, 104)


@dataclass
class FocusResult:
    image: Image.Image
    status: str
    coat_color: dict | None = None


def square_image(image):
    # DINOv3 입력 크기로 바로 패딩한다. 크기를 줄이는 단계가 따로 없으므로 전처리와 크기가 같아야 한다.
    size = VisionSettings.load().input_size
    return ImageOps.pad(image, (size, size), method=Image.Resampling.BICUBIC, color=BACKGROUND)


def prepare_focus(image, box, mask, *, color_source="single_mask"):
    """Return a bounded, aspect-preserving view; never modify the source image."""
    import numpy as np
    width, height = image.size
    if len(box) != 4 or not all(math.isfinite(x) for x in box):
        raise RuntimeError("Invalid animal box")
    x1, y1, x2, y2 = box
    if not (0 <= x1 < x2 <= width and 0 <= y1 < y2 <= height):
        raise RuntimeError("Animal box outside image")
    probabilities = np.asarray(mask)
    if probabilities.shape != (height, width) or not np.isfinite(probabilities).all():
        raise RuntimeError("Invalid animal mask")
    if (probabilities < 0).any() or (probabilities > 1).any():
        raise RuntimeError("Animal mask outside probability range")
    # Conservative pilot gates, versioned with the profile; not calibrated accuracy thresholds.
    # A small animal in a large photo is precisely where cropping can help.
    # Require usable detector-input pixels, not 45% of the whole photo.
    if min(x2-x1, y2-y1) < 64:
        return FocusResult(square_image(image), "original_small_region")
    bounds = (math.floor(x1), math.floor(y1), math.ceil(x2), math.ceil(y2))
    foreground = probabilities >= .5
    region = foreground[bounds[1]:bounds[3], bounds[0]:bounds[2]]
    ys, xs = np.nonzero(region)
    if (len(xs) == 0 or not .2 <= region.mean() <= .98
            or (xs.max()-xs.min()+1)/region.shape[1] < .75
            or (ys.max()-ys.min()+1)/region.shape[0] < .75):
        return FocusResult(square_image(image), "original_suspect_mask")
    from app.vision.coat_color import describe
    color_mask = np.zeros_like(foreground)
    color_mask[bounds[1]:bounds[3], bounds[0]:bounds[2]] = probabilities[bounds[1]:bounds[3], bounds[0]:bounds[2]] >= .9
    color = describe(image, color_mask, source=color_source)
    # Only use the selected instance, with a small context margin around its box.
    dx, dy = (x2-x1)*.1, (y2-y1)*.1
    crop = (max(0, math.floor(x1-dx)), max(0, math.floor(y1-dy)),
            min(width, math.ceil(x2+dx)), min(height, math.ceil(y2+dy)))
    with Image.fromarray((foreground*255).astype("uint8")) as alpha:
        with Image.new("RGB", image.size, BACKGROUND) as background:
            with Image.composite(image, background, alpha) as masked:
                with masked.crop(crop) as view:
                    return FocusResult(square_image(view), "animal_mask", color)
