"""Source contracts only, not a substitute for compilation or device interaction."""
import re, unittest, xml.etree.ElementTree as ET
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
MAIN=ROOT/'app/src/main'
SRC=MAIN/'java/com/abhi/ganasuno'
S=(SRC/'MainActivity.kt').read_text()
U=(SRC/'ui/PremiumUi.kt').read_text()
class Premium(unittest.TestCase):
    def test_search(self):
        self.assertRegex(S, r'ui\.postDelayed\(job,\s*400\)')
        self.assertIn('++requestSerial',S)
        self.assertIn('b.btnSearchClear.setOnClickListener',S)
        self.assertIn('b.suggestRow.addView',S)
    def test_layout_bindings(self):
        ids=set(re.findall(r'@\+id/(\w+)',(MAIN/'res/layout/activity_main.xml').read_text()))
        for name in ('btnSearchClear','suggestRow','suggestScroll','playerDock','miniThumb'):
            self.assertIn(name,ids);self.assertIn('b.'+name,S)
    def test_artwork_and_dock(self):
        self.assertIn('bitmap.getPixel',U)
        self.assertIn('dockArtwork==url',S)
        self.assertIn('ValueAnimator.areAnimatorsEnabled()',U)
        self.assertIn('onLoaded?.invoke(bitmap)',(SRC/'ui/ImageLoader.kt').read_text())
    def test_home_data(self):
        home, personalized = S.split('private fun home()', 1)[1].split('private fun refreshPersonalizedHome()', 1)
        for route in ('LibraryStore.history()', 'Batch11.quick', 'LibraryStore.mostPlayed()',
                      'LibraryStore.list("favorites")', 'refreshPersonalizedHome()'):
            self.assertIn(route, home)
        recommendations = personalized.split('private fun offlineHome', 1)[0]
        for route in ('MusicRanking.rank(', 'MusicRecommendations.fetch(', 'render(local, emptySet())',
                      '"Made For You"', '"Because You Listened To"', '"Recommended For You"'):
            self.assertIn(route, recommendations)
        fetch = (SRC/'data/MusicRecommendations.kt').read_text(encoding='utf-8')
        self.assertIn('YtApi.searchSongsAsync(query, limit)', fetch)
    def test_library_and_details(self):
        self.assertIn('GridLayoutManager(this,2)',S)
        self.assertIn('getItemViewType', (SRC/'ui/SongAdapter.kt').read_text())
        self.assertIn('collectionDetails(name,tracks',S)
        self.assertIn('collectionDetails(g.title,g.tracks',S)
        self.assertIn('collectionDetails(artist,tracks',S)
    def test_playback_routes(self):
        player=S.split('private fun playerMore(')[1].split('private fun lyricsDialog(')[0]
        for route in ('skipTrack(false)', 'skipTrack(true)', 'shuffleModeEnabled', 'repeatMode',
                      'artworkQueue()', 'lyricsDialog(', 'TenBandDialog.show(this)', 'addCurrentSongToPlaylist'):
            self.assertIn(route, player)
        self.assertRegex(S, r'ToolRow\("Sound","Audio output",[^}]+\{outputPicker\(\)\}')
    def test_theme(self):
        colors={x.get('name'):x.text for x in ET.parse(MAIN/'res/values-night/colors.xml').getroot()}
        defaults = {x.get('name'): x.text for x in ET.parse(MAIN/'res/values/colors.xml').getroot()}
        for alias, resource, value in (
            ('browse_surface', 'amoled_black', '#000000'),
            ('brand_primary', 'ice_blue', '#8EC5FF'),
            ('browse_field', 'glass_surface', '#252529'),
        ):
            self.assertEqual(colors[alias], f'@color/{resource}')
            self.assertEqual(defaults[resource], value)
if __name__=='__main__':unittest.main()
