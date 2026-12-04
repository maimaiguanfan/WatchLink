import copy
from datetime import datetime, timezone
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import sync_releases as sync


def release():
    return {
        'id': 12, 'tag_name': '0.76.4', 'body': 'Release notes',
        'draft': False, 'prerelease': False,
        'published_at': '2026-12-04T02:01:24Z',
        'updated_at': '2026-12-04T02:01:24Z',
        'assets': [{'name': 'WatchLink.apk', 'size': 3, 'digest': 'sha256:abc',
                    'state': 'uploaded', 'updated_at': '2026-12-04T02:01:24Z'}],
    }


class ReleaseSyncTests(unittest.TestCase):
    def test_wait_refreshes_incomplete_release(self):
        incomplete = release()
        incomplete['assets'] = []
        complete = release()
        with patch.object(sync.time, 'sleep'), \
                patch.object(sync.time, 'monotonic', side_effect=[0, 0]), \
                patch.object(sync, 'api', return_value=complete) as fetch:
            self.assertEqual(sync.wait_for_assets(incomplete, 60), complete)
            fetch.assert_called_once_with(f'/repos/{sync.SOURCE}/releases/12')

    def test_zero_wait_defers_missing_apk(self):
        incomplete = release()
        incomplete['assets'] = []
        with patch.object(sync, 'api') as fetch:
            self.assertIsNone(sync.wait_for_assets(incomplete, 0))
            fetch.assert_not_called()

    @patch.dict('os.environ', {'GH_SOURCE_TOKEN': 'source-test', 'GH_TOKEN': 'target-test'})
    def test_tokens_are_scoped_to_each_repository(self):
        with patch.object(sync, 'urlopen') as open_url:
            open_url.return_value.__enter__.return_value.read.return_value = b'{}'
            sync.api(f'/repos/{sync.SOURCE}/releases')
            self.assertEqual(open_url.call_args.args[0].get_header('Authorization'), 'Bearer source-test')
            sync.api(f'/repos/{sync.TARGET}/releases')
            self.assertEqual(open_url.call_args.args[0].get_header('Authorization'), 'Bearer target-test')

    def test_existing_manual_release_is_skipped_despite_different_tag(self):
        source = release()
        target = copy.deepcopy(source)
        target['tag_name'] = '169-0.76.4'
        self.assertTrue(sync.already_synced(source, [target]))
        target['assets'][0]['digest'] = 'sha256:different'
        self.assertFalse(sync.already_synced(source, [target]))

    def test_owned_draft_must_resume_not_be_skipped(self):
        source = release()
        target = copy.deepcopy(source)
        target.update(draft=True, body=sync.marker(source))
        self.assertFalse(sync.already_synced(source, [target]))
        target.update(draft=False, assets=[])
        self.assertTrue(sync.already_synced(source, [target]))

    def test_wait_for_apk_and_upload_settling(self):
        source = release()
        now = datetime(2026, 12, 4, 2, 10, tzinfo=timezone.utc)
        self.assertTrue(sync.ready(source, now))
        source['assets'][0]['updated_at'] = '2026-12-04T02:09:00Z'
        self.assertFalse(sync.ready(source, now))
        source['assets'] = []
        self.assertFalse(sync.ready(source, now))

    @patch.dict('os.environ', {'AAPT': '/sdk/aapt'})
    def test_apk_identity_comes_from_manifest(self):
        output = "package: name='io.github.maimaiguanfan.watchlink' versionCode='169' versionName='0.76.4'"
        with patch.object(sync.subprocess, 'check_output', return_value=output):
            self.assertEqual(sync.apk_version(Path('module.apk')), ('169-0.76.4', '0.76.4'))
        with patch.object(sync.subprocess, 'check_output', return_value=output.replace(sync.PACKAGE, 'other.app')):
            with self.assertRaises(ValueError):
                sync.apk_version(Path('module.apk'))

    def test_reject_path_traversal_before_downloading(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaises(ValueError):
                sync.download_asset({'name': '../escape.apk'}, Path(temp))

    def run_sync(self, *, dry_run=False, upload_error=False, target=None):
        source = release()
        calls = []

        def download(asset, directory):
            path = directory / asset['name']
            path.write_bytes(b'apk')
            return path, 'sha256:abc'

        def api(path, *, method='GET', data=None):
            calls.append((method, data))
            if data and data.get('draft') is False:
                return {'html_url': 'https://github.com/example/release', 'draft': False}
            return {'id': 99, 'assets': []}

        def upload(release_id, path):
            calls.append(('UPLOAD', path.name))
            if upload_error:
                raise RuntimeError('Upload interrupted')
            return {'size': 3, 'digest': 'sha256:abc'}

        with patch.object(sync, 'download_asset', side_effect=download), \
                patch.object(sync, 'apk_version', return_value=('169-0.76.4', '0.76.4')), \
                patch.object(sync, 'api', side_effect=api), \
                patch.object(sync, 'upload', side_effect=upload):
            try:
                sync.sync_release(source, [target] if target else [], dry_run)
            except RuntimeError:
                if not upload_error:
                    raise
        return calls

    def test_publish_only_after_upload_and_preserve_changelog(self):
        calls = self.run_sync()
        self.assertEqual([c[0] for c in calls], ['POST', 'UPLOAD', 'PATCH'])
        self.assertTrue(calls[0][1]['draft'])
        self.assertEqual(calls[0][1]['body'], 'Release notes\n\n' + sync.marker(release()))
        self.assertFalse(calls[-1][1]['draft'])

    def test_failed_upload_keeps_draft_and_next_run_resumes(self):
        calls = self.run_sync(upload_error=True)
        self.assertEqual([c[0] for c in calls], ['POST', 'UPLOAD'])
        target = {'id': 99, 'tag_name': '169-0.76.4', 'draft': True,
                  'body': sync.marker(release())}
        calls = self.run_sync(target=target)
        self.assertEqual([c[0] for c in calls], ['PATCH', 'UPLOAD', 'PATCH'])

    def test_dry_run_does_not_write(self):
        self.assertEqual(self.run_sync(dry_run=True), [])

    def test_does_not_overwrite_existing_release(self):
        target = {'id': 99, 'tag_name': '169-0.76.4', 'draft': False, 'body': ''}
        with self.assertRaisesRegex(RuntimeError, 'refusing to overwrite'):
            self.run_sync(target=target)


if __name__ == '__main__':
    unittest.main()
