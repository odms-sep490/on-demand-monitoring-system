"""Explicit simulator-only photo export; never changes the quality evaluator.

The legacy simulator sensor is 960x720. Preserve its aspect ratio when exporting
at the panorama minimum; this compatibility upscale does not create native detail.
New packaged sensors render at 1280x960. Mild unsharp masking improves the edges
of rendered surfaces without inserting texture into blank/blurred images.
"""
from PIL import Image, ImageFilter


def prepare_simulation_capture(image: Image.Image) -> Image.Image:
    image = image.convert('RGB')
    width, height = image.size
    scale = max(1.0, 1280 / max(width, height), 720 / min(width, height))
    if scale > 1:
        image = image.resize((round(width * scale), round(height * scale)), Image.Resampling.LANCZOS)
    return image.filter(ImageFilter.UnsharpMask(radius=2, percent=150, threshold=2))
