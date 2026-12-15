"""Irregular camera delivery must not shorten or accelerate a saved recording."""
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from drone.video import video_recorder as module


class VideoRecorderTimingTest(unittest.TestCase):
    def record(self, sample_times, duration, opened=True):
        clock = [0.0]
        writer = Mock()
        writer.isOpened.return_value = opened
        fake_cv = SimpleNamespace(VideoWriter_fourcc=lambda *args: 0,
                                  VideoWriter=lambda *args: writer)
        with TemporaryDirectory() as directory, patch.object(module, 'cv2', fake_cv), \
                patch.object(module, 'np', object()), \
                patch.object(module.time, 'monotonic', side_effect=lambda: clock[0]):
            recorder = module.VideoRecorder(Path(directory), fps=15, queue_size=128)
            recorder._frame_to_bgr = lambda frame: SimpleNamespace(shape=(24, 32, 3))
            recorder.start_recording('test-mission')
            for instant in sample_times:
                clock[0] = instant
                recorder.submit_frame(object())
            clock[0] = duration
            result = recorder.stop_recording()
            self.assertIsNotNone(result)
            return result, writer

    def test_sparse_camera_frames_preserve_recording_duration(self):
        result, writer = self.record([0, 0.7, 1.5], 2)
        self.assertEqual(result.frames_written, 30)
        self.assertAlmostEqual(result.frames_written / result.configured_fps, result.duration_s)
        writer.release.assert_called_once()

    def test_fast_camera_frames_do_not_make_video_longer(self):
        result, _ = self.record([i / 50 for i in range(100)], 2)
        self.assertEqual(result.frames_written, 30)

    def test_failed_writer_does_not_spin_on_missing_frames(self):
        result, _ = self.record([0, 1], 2, opened=False)
        self.assertEqual(result.frames_written, 0)

    def pending_stop(self):
        recorder = module.VideoRecorder(Path('unused-test-output'))
        recorder._recording = True
        recorder._worker = Mock()
        recorder._worker.is_alive.return_value = False
        recorder._stop_event = Mock()
        recorder._path = Path('previous-recording.mp4')
        recorder._writer = Mock()
        return recorder

    def test_new_recording_cannot_start_between_worker_exit_and_writer_release(self):
        recorder = self.pending_stop()
        attempts = []
        def restart_during_join(**kwargs):
            try:
                recorder.start_recording('next')
            except RuntimeError as exc:
                attempts.append(str(exc))
        recorder._worker.join.side_effect = restart_during_join
        with TemporaryDirectory() as directory, patch.object(module, 'cv2', Mock()), \
                patch.object(module, 'np', object()), patch.object(module.threading, 'Thread', Mock()):
            recorder.output_dir = Path(directory)
            recorder.stop_recording()
        self.assertEqual(attempts, ['Previous recording is still finishing'])

    def test_timed_out_stop_can_be_retried_without_reusing_the_old_writer(self):
        recorder = self.pending_stop()
        worker = recorder._worker
        writer = recorder._writer
        worker.is_alive.return_value = True
        with self.assertRaisesRegex(RuntimeError, 'did not finish'):
            recorder.stop_recording()
        writer.release.assert_not_called()
        self.assertTrue(recorder.is_recording())
        worker.is_alive.return_value = False
        result = recorder.stop_recording()
        self.assertIsNotNone(result)
        self.assertEqual(result.path, Path('previous-recording.mp4'))
        writer.release.assert_called_once()
        self.assertFalse(recorder.is_recording())


if __name__ == '__main__':
    unittest.main()
