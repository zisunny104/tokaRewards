package dev.toka.rewards;

import org.junit.Test;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import java.util.*;
import java.util.regex.*;
import static org.junit.Assert.*;

public class FeatureLanguageTest {
    @Test public void itemPreviewBoundsDoNotAlterUnicodeOrAllowExtraStatusLines() {
        assertEquals("Name",Campaigns.displayName("Na\nme"));
        String longName="😀".repeat(100);String shown=Campaigns.displayName(longName);
        assertEquals(81,shown.codePointCount(0,shown.length()));assertTrue(shown.endsWith("…"));assertEquals(200,longName.length());
    }
    private Map<String,String> flatten(String prefix, Map<?,?> map) {
        var out = new TreeMap<String,String>();
        map.forEach((key,value)->{String path=prefix.isEmpty()?key.toString():prefix+"."+key;if(value instanceof Map<?,?> nested)out.putAll(flatten(path,nested));else out.put(path,String.valueOf(value));});return out;
    }
    private Map<String,String> language(String name) throws Exception {
        var options=new LoaderOptions();options.setAllowDuplicateKeys(false);
        try(var stream=getClass().getClassLoader().getResourceAsStream("lang/"+name+".yml")){return flatten("",new Yaml(new SafeConstructor(options)).load(stream));}
    }
    private Set<String> parameters(String text){Set<String> result=new TreeSet<>();var m=Pattern.compile("\\$\\{[0-9]+}").matcher(text);while(m.find())result.add(m.group());return result;}
    @Test public void allCampaignKeysAndParametersMatchAcrossLanguages() throws Exception {
        var zh=language("zh-TW");var en=language("en-US");var keys=new TreeSet<>(zh.keySet());keys.addAll(en.keySet());
        for(String key:keys)if(key.startsWith("campaign.")){assertTrue(key,zh.containsKey(key));assertTrue(key,en.containsKey(key));assertFalse(key,zh.get(key).isBlank());assertFalse(key,en.get(key).isBlank());assertEquals(key,parameters(zh.get(key)),parameters(en.get(key)));}
        String source=java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/dev/toka/rewards/Campaigns.java"));
        var matcher=Pattern.compile("\\b(?:t|b)\\(\"([A-Za-z0-9_.]+)\"").matcher(source);
        while(matcher.find()){String key=matcher.group(1);if(!key.endsWith("."))assertTrue(key,zh.containsKey("campaign."+key));}
    }
    @Test public void expiredCheckInStreakDoesNotQualifyAnActivity() {
        var profile=new com.google.gson.JsonObject();profile.addProperty("lastDay","2027-01-01");profile.addProperty("streak",7);
        assertEquals(7,Campaigns.currentStreak(profile,java.time.LocalDate.parse("2027-01-02")));
        assertEquals(0,Campaigns.currentStreak(profile,java.time.LocalDate.parse("2027-01-03")));
    }
}
