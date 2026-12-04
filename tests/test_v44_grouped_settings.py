"""Source contracts for grouped Settings. Does not replace Android UI testing."""
import re, unittest
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
S=(ROOT/'app/src/main/java/com/abhi/ganasuno/MainActivity.kt').read_text(encoding="utf-8")
G=(ROOT/'app/src/main/java/com/abhi/ganasuno/ui/GlassFeatureCard.kt').read_text(encoding="utf-8")
CAT=S.split('private fun settingsRows():List<ToolRow>{',1)[1].split('// ------------------------------------------------------------------ search',1)[0]
SECTIONS=S.split('private val settingsSections = listOf(',1)[1].split('private fun openSettings(){',1)[0]

# Expected Settings routes for the current release. Descriptions can change independently.
EXPECTED_ROUTES = """\
Appearance|Liquid Glass effects|choose("Liquid Glass",listOf("Full effects","Reduced effects")){n->LibraryStore.option("glass_reduced",n,true);glassDock.configure(n==1);toast("Glass settings saved")}
Playback|Audio & video quality|SettingsDialog.show(this)
Playback|Queue & sleep preferences|queuePreferences()
Playback|Crossfade & DJ transitions|transitionMenu()
Playback|Manual fade|fadeMenu()
Sound|Audio output|outputPicker()
Playback|Explicit content|v8MenuAction(1)
Playback|Video playback mode|batch14MenuAction(0)
Sound|Device equalizer|com.abhi.ganasuno.ui.EqualizerDialog.show(this) { toolsMenuAction(9) }
Sound|10-band software EQ|com.abhi.ganasuno.ui.TenBandDialog.show(this)
Sound|8D Audio & Delay|dspMenu()
Sound|Reverb and preamp|advanced.menuAction(0)
Sound|Track waveform and music tags|moreFeaturesAction(10)
Player & appearance|Player style|advanced.menuAction(1)
Player & appearance|Animated artwork|v8MenuAction(3)
Player & appearance|Download animated artwork|batch22MenuAction(4)
Player & appearance|Theme|toolsMenuAction(3)
Player & appearance|Theme colours|moreFeaturesAction(0)
Player & appearance|Language and RTL|v8MenuAction(8)
Discovery|Curated playlists|v8MenuAction(4)
Discovery|Related artists|v8MenuAction(5)
Discovery|Country & discovery feed|toolsMenuAction(8)
Discovery|Current track metadata|moreFeaturesAction(16)
Discovery|Curator channels|batch22MenuAction(2)
Discovery|Alternative song versions|batch22MenuAction(0)
Storage|Cloud Sync|openCloudSync()
Storage|Backup and restore|backupHub()
Storage|Playback cache|mediaCacheMenu()
Storage|Thumbnail & artwork cache|thumbnailStorage()
Storage|Downloaded animated artwork cache|batch22MenuAction(5)
Storage|Waveform cache|batch15MenuAction(4)
Integrations|Listen Together|rooms.open()
Integrations|Community & charts|moreFeaturesAction(18)
Integrations|Online catalogue|publicCatalogue.settings()
Integrations|MusicBrainz contact|musicCatalogue.forgetContact()
Integrations|Blog notifications|accountTools().blog()
Integrations|AI playlist suggestions|advanced.menuAction(5)
Integrations|AI listening recap|advanced.menuAction(6)
System & privacy|Stop service on exit|advanced.menuAction(8)
System & privacy|System sound settings|advanced.menuAction(9)
System & privacy|Diagnostics|diagnostics()
Playback|Playback troubleshooting|showPlaybackHelp()
System & privacy|Developer diagnostics|moreFeaturesAction(5)
System & privacy|Update checks|advanced.updates()
System & privacy|Current playback format|currentFormat()
System & privacy|Combined song information|batch22MenuAction(1)
System & privacy|Look up release year|batch14MenuAction(2)
System & privacy|About & privacy|toolsMenuAction(7)
System & privacy|Release notes and support|releaseNotes()
System & privacy|Developer information|advanced.menuAction(7)
"""

class GroupedSettings(unittest.TestCase):
    def test_seven_groups_cover_all_settings_once(self):
        entries=re.findall(r'SettingsSection\("([^"]+)","[^"]+",setOf\(([^\n]+)\)\)',SECTIONS)
        self.assertEqual([name for name,_ in entries],['Appearance','Playback','Sound & Effects','Discovery','Storage & Backups','Account & Integrations','System & Privacy'])
        groups=[g for _,source in entries for g in re.findall(r'"([^"]+)"',source)]
        rows=re.findall(r'ToolRow\("([^"]+)","([^"]+)"',CAT)
        self.assertEqual(len(rows),len(set(rows)))
        self.assertEqual(len(groups),len(set(groups)))
        self.assertEqual(set(groups),{group for group,_ in rows})
        for _, source in entries:
            section_groups = set(re.findall(r'"([^"]+)"', source))
            self.assertTrue(any(group in section_groups for group, _ in rows))
    def test_root_cards_search_and_group(self):
        root=S.split('private fun openSettings(){',1)[1].split('private fun openSettingsGroup(',1)[0]
        self.assertIn('ToolRow("Settings",section.title,section.detail){openSettingsGroup(section.title)}',root)
        self.assertIn('renderRows(rows,true,showHeadings=false,searchRows=all)',root)
        self.assertIn('val candidates=if(terms.isEmpty())rows else searchRows',S)
        sub=S.split('private fun openSettingsGroup(',1)[1].split('private fun settingsRows()',1)[0]
        self.assertIn('settingsRows().filter{it.group in section.groups}',sub)
        self.assertIn('renderRows(rows,true,showHeadings=false)',sub)
        self.assertIn('settingsGroup=group',sub)
        self.assertIn('?:return openSettings()',sub)
    def test_back_and_state(self):
        self.assertRegex(S, r'page\s*==\s*"Settings"\s*&&\s*settingsGroup\s*!=\s*null\s*->\s*openSettings\(\)')
        for needle in ['if(next!="Settings")settingsGroup=null', 'outState.putString("settings_group",settingsGroup)', 'savedInstanceState?.getString("settings_group")']:
            self.assertIn(needle,S)
    def test_icons(self):
        for name in ['appearance','playback','sound & effects','discovery','storage','account & integrations','system & privacy']:
            self.assertIn('group=="Settings" && t=="'+name+'"',G)
    def test_current_actions_are_wired(self):
        pattern = r'^\s*ToolRow\("([^"]+)","([^"]+)","[^"]*"\)\{(?:([^\n]+)|\n(.*?)^[ \t]*)\}[,)]?$'
        actual = [(group, title, (inline or block).strip())
                  for group, title, inline, block in re.findall(pattern, CAT, re.M | re.S)]
        expected = [tuple(row.split("|", 2)) for row in EXPECTED_ROUTES.splitlines()]
        self.assertCountEqual(actual, expected)
if __name__=='__main__': unittest.main()
