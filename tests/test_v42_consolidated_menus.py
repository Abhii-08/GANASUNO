"""Regression contracts for consolidated routes; not device instrumentation."""
from pathlib import Path
import re, unittest
S=(Path(__file__).resolve().parents[1]/'app/src/main/java/com/abhi/ganasuno/MainActivity.kt').read_text()
def body(name, next_name):
    return S.split('private fun '+name+'(',1)[1].split('private fun '+next_name+'(',1)[0]
def titles(text):
    return re.findall(r'ToolRow\((?:"[^"]+"|group),\s*"([^"]+)"',text)
class ConsolidatedMenus(unittest.TestCase):
    def test_library_single_entry_per_hub(self):
        lib = body('openLibrary', 'renderRows')
        top, groups = lib.split('private fun openLibraryGroup', 1)
        self.assertEqual(titles(top), ['Favourites', 'Playlists', 'Downloads', 'Listening History',
                                       'Collection', 'Storage & Backups', 'Settings'])
        for name in ['Artists and Albums', 'Library layout', 'Create or manage playlists', 'Recently Played']:
            self.assertEqual(titles(groups).count(name), 1)
    def test_offline_actions(self):
        off=body('offlineMenu','animatedStorage')
        for token in ['0->showLocalList(LibraryStore.list("local")','1->importAudio.launch','2->batch22MenuAction(6)','3->moreFeaturesAction(20)','4->MaterialAlertDialogBuilder','5->offlineAudit()']:
            self.assertIn(token,off)
    def test_management_actions(self):
        self.assertIn('LibraryStore.option("ui_grid", it, true)', body('chooseLibraryLayout', 'manageVisibleSongs'))
        manage = body('manageVisibleSongs', 'playlistHub')
        for token in ('"Sort visible songs"', '"Bulk actions"', 'LibraryStore.ordered(songs, order, scope)', 'else bulkMenu()'):
            self.assertIn(token, manage)
        groups = body('openLibraryGroup', 'refreshSettingIndicators')
        for label, route in (
            ("Create or manage playlists", "playlistsMenu()"),
            ("Import playlist links", "advanced.menuAction(3)"),
            ("Export playlist links", "advanced.menuAction(4)"),
            ("Shareable playlist links", "sharedPlaylists().show()"),
            ("Saved YouTube playlists", "v8MenuAction(6)"),
            ("Share a saved online playlist link", "playlistLinkMenu()"),
        ):
            self.assertRegex(groups, rf'ToolRow\(group,"{re.escape(label)}".*?\)\{{{re.escape(route)}\}}')
        for token in ('0 -> openCloudSync()', '1->exportLibrary.launch', '2->restoreLibrary.launch',
                      '3->backupMenu()', '4->moreFeaturesAction(3)', '5->moreFeaturesAction(4)',
                      '6->moreFeaturesAction(1)', '7->moreFeaturesAction(2)'):
            self.assertIn(token, body('backupHub', 'playlistsMenu'))
    def test_history(self):
        h=body('historyMenu','wrapped')
        for token in ['0->showLocalList','10->mostPlayedMenu()','11->wrapped()','12->showLocalList(LibraryStore.mostPlayed()','13->decadeMenu()','intArrayOf(7,30,90,0)[i-2]','Clear listening history']:
            self.assertIn(token,h)
    def test_search_and_settings(self):
        search = body('renderSearchBrowse', 'openLibrary')
        self.assertEqual(re.findall(r'"([^"]+)"\s+to\s+\{', search),
                         ['Artists & albums', 'Videos', 'Live stations', 'Online catalogue'])
        self.assertIn('doSearch(b.search.text.toString())', S)
        settings = S.split('private fun settingsRows()', 1)[1].split('// ------------------------------------------------------------------ search')[0]
        self.assertEqual(len(titles(settings)), 50)
        for action in ('offlineMenu()', 'historyMenu()', 'libraryMenu()', 'discoverMenu()', 'publicCatalogue.show()', 'advanced.artists()'):
            self.assertNotIn(action, settings)
        for action in ('backupHub()', 'openCloudSync()', 'publicCatalogue.settings()', 'advanced.menuAction(7)'):
            self.assertIn(action, settings)
        self.assertNotIn('toolsMenu()', settings)
    def test_library_contextual_more(self):
        self.assertIn('b.btnSectionMore.visibility=View.GONE', body('selectPage', 'showSongContent'))
        self.assertIn('if(page=="Library")b.btnSectionMore.visibility=View.VISIBLE', body('showSongContent', 'showToolsContent'))
        self.assertIn('b.btnSectionMore.setOnClickListener { manageVisibleSongs() }', body('setupNavigation', 'selectPage'))
if __name__=='__main__':unittest.main()
