from pathlib import Path
import unittest
ROOT=Path(__file__).resolve().parents[1]
MAIN=(ROOT/'app/src/main/java/com/abhi/ganasuno/MainActivity.kt').read_text()
FLIP=(ROOT/'app/src/main/java/com/abhi/ganasuno/ui/AnimatedPlaylistGreeting.kt').read_text()
class HomeHeaderFlip(unittest.TestCase):
    def test_home_only_binding(self):
        home=MAIN.split('private fun home() {',1)[1].split('private fun offlineHome()',1)[0]
        self.assertIn('playlistGreeting.bind()',home)
        self.assertEqual(MAIN.count('playlistGreeting.bind()'),1)
        self.assertIn('b.homeProfile.visibility=if(next=="Home")View.VISIBLE else View.GONE',MAIN)
    def test_disable_on_other_screens(self):
        self.assertIn('private fun stopHomeGreeting() { playlistGreeting.unbind() }', MAIN)
        for name, following in [('selectPage', 'showSongContent'), ('showToolsContent', 'openSearch'),
                                ('showLocalList', 'catalogueTracks')]:
            section = MAIN.split(f'private fun {name}(', 1)[1].split(f'private fun {following}(', 1)[0]
            self.assertIn('clearPlaylistGreeting()', section)
        self.assertIn('private fun showSongContent(){stopHomeGreeting()', MAIN)
    def test_account_refresh(self):
        self.assertIn('homeAuth?.currentUser?.takeUnless { it.isAnonymous }',MAIN)
        self.assertIn('homeAuth?.addAuthStateListener(homeAuthListener)',MAIN)
        self.assertIn('homeAuth?.removeAuthStateListener(homeAuthListener)',MAIN)
        self.assertIn('playlistGreeting.updateUsername(username)',MAIN)
        self.assertIn('setImageResource(if (initial == null) R.drawable.ic_profile else 0)',MAIN)
    def test_playback_source_is_preserved(self):
        self.assertIn('startQueue(songs, index, displayedSource)',MAIN)
        self.assertIn('saved.sources.getOrNull(it.index)',MAIN)
    def test_only_header_view_and_no_layout_mutation(self):
        self.assertIn('AnimatedPlaylistGreeting(b.headerFlipCard, b.sectionTitle, b.sectionSubtitle)',MAIN)
        self.assertIn('title.maxLines = 2',FLIP)
        self.assertIn('title.maxLines = originalMaxLines',FLIP)
        self.assertIn('height = originalTitleHeight',FLIP)
        self.assertNotIn('setBackground',FLIP)
        self.assertNotIn('textSize =',FLIP)
        self.assertIn('progress >= .5f',FLIP)
    def test_reduced_effects_and_lifecycle(self):
        for t in ('areAnimatorsEnabled()','!reduced()','isTouchExplorationEnabled','hasWindowFocus()','card.removeCallbacks(next)','removeAllUpdateListeners()','card.removeOnAttachStateChangeListener'):
            self.assertIn(t,FLIP)
        self.assertIn('playlistGreeting.setForeground(false)',MAIN)
if __name__=='__main__':unittest.main()
