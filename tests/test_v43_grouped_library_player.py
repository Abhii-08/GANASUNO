"""Source wiring checks; Android interaction must still be tested on a device."""
from pathlib import Path
import re, unittest, xml.etree.ElementTree as ET
R=Path(__file__).resolve().parents[1]
S=(R/'app/src/main/java/com/abhi/ganasuno/MainActivity.kt').read_text()
def section(a,b): return S.split('private fun '+a+'(',1)[1].split('private fun '+b+'(',1)[0]
class GroupedLibraryPlayer(unittest.TestCase):
 def test_library_root_cards(self):
  top=section('openLibrary','openLibraryGroup')
  self.assertEqual(re.findall(r'ToolRow\("Library",\s*"([^"]+)"',top),
                   ['Favourites','Playlists','Downloads','Listening History','Collection','Storage & Backups','Settings'])
  for group in ('Collection','Playlists','Listening'):
   self.assertIn(f'openLibraryGroup("{group}")',top)
  for route in ('offlineMenu()', 'backupHub()', 'openSettings()'):
   self.assertIn(route, top)
 def test_group_routes_and_back(self):
  g=section('openLibraryGroup','renderRows')
  for route in ['localCatalogue()','favouriteCollections()','podcastMenu()','playlistsMenu()','advanced.menuAction(3)','advanced.menuAction(4)','sharedPlaylists().show()','mostPlayedMenu()','dateInsights()','monthlyRecap()','wrapped()','decadeMenu()','chooseLibraryLayout()','LibraryStore.history().asReversed()']:
   self.assertIn(route,g)
  self.assertIn('setOnClickListener{openLibrary()}',g)
  self.assertIn('libraryGroup?.let(::openLibraryGroup) ?: openLibrary()',S)
  self.assertRegex(S,r'page\s*==\s*"Library"\s*&&\s*libraryGroup\s*!=\s*null\s*->\s*openLibrary\(\)')
 def test_player_direct_controls(self):
  p=section('nowPlaying','lyricsDialog')
  self.assertIn('button(extra,"Queue"){artworkQueue()}',p)
  self.assertIn('button(extra,"Lyrics")',p)
  self.assertIn('button(tools, "More options") { playerMore(fullscreen) }',p)
  self.assertIn('button(tools, "Add to Playlist", ::addCurrentSongToPlaylist)',p)
  for old in ['setNeutralButton("Controls")','button(videoRow','button(sound','button(analysisRow','button(extra,"♥")']:
   self.assertNotIn(old,p)
 def test_player_advanced_routes(self):
  p=section('playerMore','nowPlaying')
  for route in ['fromPlayer = true','playbackSpeedAndPitch()','fadeMenu()','analyzeTrack(fromMediaItem(it))','openVideo()','nowPlaying(!fullscreen)','addCurrentSongToPlaylist()']:
   self.assertIn(route,p)
  self.assertIn('currentPlayerDialog?.dismiss(); nowPlaying(!fullscreen)',p)
  self.assertIn('val song = controller?.currentMediaItem?.let(::fromMediaItem)',section('addCurrentSongToPlaylist','addSongsToPlaylist'))
  self.assertIn('if(fromPlayer)labels.removeAll(listOf("Toggle favourite","Lyrics","Analyze audio and waveform","Play video"))',S)
 def test_heart_state(self):
  p=section('nowPlaying','lyricsDialog')
  for v in ['if(saved)ContextCompat.getColor(this,R.color.baby_pink)','R.drawable.player_heart_filled','R.drawable.player_heart_outline','LibraryStore.list("favorites").any','LibraryStore.toggleFavorite(fromMediaItem(it))','setFavourite(saved)','last=current.id;syncFavourite()','Remove from favourites','Add to favourites']:
   self.assertIn(v,p)
  self.assertNotIn('button(extra,"♥")',p)
  for name in ['outline','filled']:
   x=ET.parse(R/f'app/src/main/res/drawable/player_heart_{name}.xml').getroot()
   self.assertEqual(x.find('path').get('{http://schemas.android.com/apk/res/android}fillColor'),'#00000000' if name=='outline' else '#FFFFFFFF')
if __name__=='__main__': unittest.main()
