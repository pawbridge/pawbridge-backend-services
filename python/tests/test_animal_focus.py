import unittest
import numpy as np
from PIL import Image
from app.vision.animal_focus import prepare_focus, square_image, BACKGROUND


class AnimalFocusTest(unittest.TestCase):
    def test_full_portrait_keeps_top_and_bottom_in_a_square_without_mutating_source(self):
        with Image.new("RGB", (40, 80), "red") as image:
            image.paste("blue", (0, 60, 40, 80))
            before = image.tobytes()
            with square_image(image) as result:
                self.assertEqual(result.size, (256, 256))
                self.assertEqual(result.getpixel((128, 0)), (255, 0, 0))
                self.assertEqual(result.getpixel((128, 255)), (0, 0, 255))
                self.assertEqual(result.getpixel((0, 128)), BACKGROUND)
            self.assertEqual(image.tobytes(), before)

    def test_single_valid_mask_suppresses_background_without_rewriting_source(self):
        y, x = np.mgrid[:100, :100]
        mask = (((x-50)/39)**2 + ((y-50)/39)**2 < 1).astype(float)
        with Image.new("RGB", (100, 100), "red") as image:
            before = image.tobytes()
            result = prepare_focus(image, [10, 10, 90, 90], mask)
            with result.image as view:
                self.assertEqual(result.status, "animal_mask")
                self.assertEqual(view.getpixel((128, 128)), (255, 0, 0))
                self.assertEqual(view.getpixel((0, 0)), BACKGROUND)
            self.assertEqual(image.tobytes(), before)

    def test_small_region_or_partial_mask_uses_full_photo_and_records_fallback(self):
        partial = np.zeros((100, 100)); partial[20:40, 20:80] = 1
        for box, mask, reason in [([10, 20, 90, 50], partial, "original_small_region"),
                                  ([10, 10, 90, 90], partial, "original_suspect_mask")]:
            with Image.new("RGB", (100, 100), "red") as image:
                result = prepare_focus(image, box, mask)
                with result.image as view:
                    self.assertEqual(result.status, reason)
                    self.assertEqual(view.getpixel((0, 0)), (255, 0, 0))

    def test_invalid_detector_geometry_is_an_error_not_a_successful_fallback(self):
        with Image.new("RGB", (100, 100)) as image:
            for box, mask in [([10, 10, 110, 90], np.zeros((100,100))),
                              ([10, 10, 90, 90], np.zeros((50,50))),
                              ([10, 10, 90, 90], np.full((100,100), float("nan")))]:
                with self.subTest(box=box), self.assertRaises(RuntimeError):
                    prepare_focus(image, box, mask)

    def test_clear_animal_is_not_rejected_just_because_it_occupies_a_small_photo_fraction(self):
        y,x = np.mgrid[:500,:500]
        mask = (((x-250)/49)**2 + ((y-250)/49)**2 < 1).astype(float)
        with Image.new("RGB",(500,500),"red") as image:
            result=prepare_focus(image,[200,200,300,300],mask)
            with result.image as view:
                self.assertEqual(result.status,"animal_mask")
                self.assertEqual(view.getpixel((128,128)),(255,0,0))
