"""Plain photos in formats the services do not accept, and a spy on each format's parser."""
import io
from contextlib import ExitStack, contextmanager
from unittest.mock import patch

from PIL import GifImagePlugin, Image, TiffImagePlugin, XbmImagePlugin

# Pillow picks a parser by the file's leading bytes, so a plain file of each format
# reaches that parser unless Image.open is limited to the accepted formats.
PARSERS = {
    "GIF": ("RGB", GifImagePlugin.GifImageFile),
    "TIFF": ("RGB", TiffImagePlugin.TiffImageFile),
    "XBM": ("1", XbmImagePlugin.XbmImageFile),
}


def unsupported_photo(format):
    mode, _ = PARSERS[format]
    buffer = io.BytesIO()
    with Image.new(mode, (16, 16)) as image:
        image.save(buffer, format=format)
    return buffer.getvalue()


@contextmanager
def parser_spies():
    """Count calls to each unsupported format's parser; the parser still runs."""
    with ExitStack() as stack:
        yield {format: stack.enter_context(patch.object(parser, "_open", autospec=True, side_effect=parser._open))
               for format, (_, parser) in PARSERS.items()}
