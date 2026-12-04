from release_metadata import assert_release_metadata
from pathlib import Path
import unittest, xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'app/src/main/java/com/abhi/ganasuno'
MAIN=(SRC/'MainActivity.kt').read_text()
FLIP=(SRC/'ui/AnimatedPlaylistGreeting.kt').read_text()
CARD=(SRC/'ui/GlassFeatureCard.kt').read_text()
class GlassHeaderSearch(unittest.TestCase):
 def test_header_uses_same_glass_and_rotates(self):
  self.assertIn('card.background = GlassFeatureStyle.surface(context, 24)',FLIP)
  self.assertIn('card.foreground = GlassFeatureStyle.ripple(context, 24)',FLIP)
  self.assertIn('card.rotationY = PlaylistGreeting.angle(progress)',FLIP)
 def test_header_restores_original_style(self):
  self.assertIn('card.background = originalBackground',FLIP)
  self.assertIn('card.foreground = originalForeground',FLIP)
  self.assertIn('card.setPaddingRelative(originalPaddingStart, originalPaddingTop, originalPaddingEnd, originalPaddingBottom)',FLIP)
 def test_search_uses_glass_shortcuts_and_genre_browse(self):
  search = MAIN.split('private fun renderSearchBrowse()', 1)[1].split('private fun openLibrary()', 1)[0]
  self.assertIn('browse.render(LibraryStore.frequentSearches()', search)
  self.assertIn('SearchBrowseView(this, b.toolsContent)', search)
  self.assertRegex(search, r'PremiumUi\(this, b.toolsContent\)\.links\(\s*"Browse by type"')
  self.assertIn('renderRows(rows,false,showHeadings=false)', MAIN.split('private fun openLibrary()', 1)[1])
  self.assertIn('GlassFeatureStyle.surface(context, 16)', (SRC/'ui/PremiumUi.kt').read_text(encoding='utf-8'))
  self.assertIn('GlassFeatureStyle.surface(context, if(quiet) 16 else 24)', CARD)
 def test_new_vectors(self):
  for n in ['video','radio']:
   self.assertEqual(ET.parse(ROOT/f'app/src/main/res/drawable/glass_feature_{n}.xml').getroot().tag,'vector')
 def test_version(self):
  assert_release_metadata(self, ROOT)
if __name__=='__main__': unittest.main()
