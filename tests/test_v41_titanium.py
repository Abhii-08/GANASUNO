from release_metadata import assert_release_metadata
"""Static checks of the titanium action theme and settings control wiring."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
RES=ROOT/'app/src/main/res'
SRC=ROOT/'app/src/main/java/com/abhi/ganasuno'
A='{http://schemas.android.com/apk/res/android}'
class TitaniumGrey(unittest.TestCase):
 def test_titanium_blue_palette_in_both_modes(self):
     def colors(mode):
         return {e.attrib['name']: e.text for e in ET.parse(RES/mode/'colors.xml').getroot()}
     light, dark = colors('values'), colors('values-night')
     for name, value in {
         'amoled_black': '#000000', 'titanium_grey': '#8E8E93', 'glass_surface': '#252529',
         'ice_blue': '#8EC5FF', 'midnight_blue': '#101C2E', 'primary_white': '#FFFFFF',
         'baby_pink': '#FFB6C1',
     }.items():
         self.assertEqual(light[name], value)
     self.assertEqual(light['brand_primary'], '#245988')
     self.assertEqual(light['brand_on_primary'], '@color/primary_white')
     self.assertEqual(dark['brand_primary'], '@color/ice_blue')
     self.assertEqual(dark['brand_on_primary'], '@color/midnight_blue')
 def test_material_action_theme(self):
  theme=ET.parse(RES/'values/themes.xml').getroot().find("style[@name='Theme.Ganasuno']")
  values={i.attrib['name']:i.text for i in theme}
  self.assertEqual(values['colorPrimary'],'@color/brand_primary')
  self.assertEqual(values['colorOnPrimary'],'@color/brand_on_primary')
  self.assertEqual(values['colorAccent'],'?attr/colorPrimary')
  self.assertNotIn('colorError',values)
  source=(SRC/'ui/PremiumUi.kt').read_text()
  self.assertIn('setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.brand_primary))',source)
  self.assertNotIn('0xfffa4055',source)
 def test_home_profile_and_library_settings_route(self):
     root = ET.parse(RES/'layout/activity_main.xml').getroot()
     profile = root.find(f".//*[@{A}id='@+id/homeProfile']")
     self.assertEqual(profile.get(A+'layout_width'), '48dp')
     self.assertEqual(profile.get(A+'layout_height'), '48dp')
     button = profile.find(f"./*[@{A}id='@+id/btnProfile']")
     self.assertEqual(button.get(A+'src'), '@drawable/ic_profile')
     self.assertEqual(button.get(A+'background'), '@drawable/glass_profile_field')
     self.assertEqual(button.get(A+'contentDescription'), 'Profile')
     main = (SRC/'MainActivity.kt').read_text(encoding='utf-8')
     library = main.split('private fun openLibrary()', 1)[1].split('private fun openLibraryGroup(', 1)[0]
     self.assertRegex(library, r'ToolRow\("Library", "Settings",[^}]+\{ openSettings\(\) \}')
     self.assertRegex(main, r'b\.btnProfile\.setOnClickListener\s*\{\s*profileAction\(\)')
 def test_glass_drawables(self):
  for mode in ('drawable','drawable-night'):
   surface=ET.parse(RES/mode/'glass_settings_field.xml').getroot()
   self.assertEqual(surface.tag,'ripple')
   layers=surface.findall('item/layer-list/item/shape')
   self.assertEqual(len(layers),2)
   self.assertEqual(layers[0].find('corners').get(A+'radius'),'17dp')
   self.assertIsNotNone(layers[0].find('stroke'))
   self.assertTrue(all(s.find('gradient') is not None for s in layers))
  icon=ET.parse(RES/'drawable/ic_settings_menu.xml').getroot()
  self.assertEqual(icon.tag,'vector')
  self.assertEqual(icon.find('path').get(A+'strokeLineCap'),'round')
  self.assertEqual(icon.find('path').get(A+'pathData').count('M'),3)
 def test_version(self):
  assert_release_metadata(self, ROOT)
if __name__=='__main__':unittest.main()
