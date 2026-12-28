package rs.mediacore.alpha;
import org.junit.Test;
import java.util.*;
import org.schabi.newpipe.extractor.MediaFormat;
import static org.junit.Assert.*;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem;
import org.schabi.newpipe.extractor.stream.*;
public class PipesTest{
 @Test public void httpsOnly(){
  assertTrue(Pipes.valid("https://example.org/music.mp3"));
  for(String s:new String[]{null,"","http://example.org","file:///tmp/song","https://user@example.org","https:///file"})assertFalse(Pipes.valid(s));
 }
 @Test public void distinctResults(){
  var song=new StreamInfoItem(0,"https://www.youtube.com/watch?v=aqz-KE-bpKQ","Film",StreamType.VIDEO_STREAM);
  var playlist=new PlaylistInfoItem(0,"https://www.youtube.com/playlist?list=PLabc","Lista");
  var bad=new PlaylistInfoItem(0,"file:///tmp","Other");
  var out=Pipes.collect(Arrays.asList(song,playlist,song,bad));
  assertEquals(2,out.size());assertEquals("Snimak",out.get(0).kind);assertEquals("Lista",out.get(1).kind);
 }
 @Test public void nothingIsDropped(){
  var items=new ArrayList<PlaylistInfoItem>();
  for(int i=0;i<50;i++)items.add(new PlaylistInfoItem(0,"https://example.org/"+i,"List "+i));
  assertEquals(50,Pipes.collect(items).size());
 }
 @Test public void addressKinds(){
  assertEquals("Snimak",Pipes.kind("https://www.youtube.com/watch?v=aqz-KE-bpKQ"));
  assertEquals("Lista",Pipes.kind("https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"));
  assertEquals("Kanal",Pipes.kind("https://www.youtube.com/@BlenderOfficial"));
  assertEquals("Lista",Pipes.kind("https://soundcloud.com/artist/sets/album"));
  assertEquals("Snimak",Pipes.kind("https://example.org/x"));
 }
 @Test public void wishForAWholeList(){
  var a=new Pipes.Choice("","https://e.org/a","m4a",false,false,128,null);
  var o=new Pipes.Choice("","https://e.org/o","opus",false,false,160,null);
  var m=new Pipes.Choice("","https://e.org/m","mp3",false,false,128,null);
  var big=new Pipes.Choice("","https://e.org/2","webm",true,false,2160,o);
  var hd=new Pipes.Choice("","https://e.org/1","mp4",true,false,1080,a);
  var sd=new Pipes.Choice("","https://e.org/4","mp4",true,false,480,a);
  var all=List.of(big,hd,sd,o,a);
  assertSame(o,Pipes.again(all,"auto:opus"));
  assertSame(a,Pipes.again(List.of(m,o,a),"auto:m4a"));
  assertSame(a,Pipes.again(List.of(a),"auto:opus"));
  assertSame(a,Pipes.again(all,Pipes.ANY_SOUND));assertSame(m,Pipes.again(List.of(o,a,m),Pipes.ANY_SOUND));
  assertSame(hd,Pipes.again(all,Pipes.anyPicture(1080)));assertSame(sd,Pipes.again(all,Pipes.anyPicture(720)));
  assertSame("nothing small enough",big,Pipes.again(List.of(big,o),Pipes.anyPicture(480)));
  assertNull(Pipes.again(List.of(a),Pipes.anyPicture(480)));
 }
 /** Contacts real services: ./gradlew :provider:test -Plive */
 @Test public void livePages()throws Exception{
  org.junit.Assume.assumeTrue(Boolean.getBoolean("live"));
  var list=new Pipes.Entry("","https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI","Lista","","");
  var channel=new Pipes.Entry("","https://www.youtube.com/@BlenderOfficial","Kanal","","");
  for(var first:List.of(Pipes.search("YouTube","blender"),Pipes.search("SoundCloud","ambient"),Pipes.search("Bandcamp","ambient"),Pipes.open(list),Pipes.open(channel))){
   var urls=new HashSet<String>();for(var e:first.items)urls.add(e.url);
   int before=urls.size();
   System.out.println("LIVE page '"+first.name+"' "+before+" more="+(first.more!=null));
   assertTrue(before>0);
   if(first.more==null)continue;
   for(var e:first.more.load().items)urls.add(e.url);
   System.out.println("LIVE   after next page "+urls.size());
   assertTrue(urls.size()>before);
  }
 }
 /** Contacts real services: ./gradlew :provider:test -Plive */
 @Test public void liveSubtitlesAndSongs()throws Exception{
  org.junit.Assume.assumeTrue(Boolean.getBoolean("live"));
  var songs=Pipes.search(Pipes.SONGS,"Coldplay Yellow").items;
  for(var e:songs.subList(0,Math.min(3,songs.size())))System.out.println("LIVE song "+e.title+" | "+e.author+" | "+e.seconds+" "+e.url);
  assertFalse(songs.isEmpty());
  int read=0;
  for(String id:new String[]{"dQw4w9WgXcQ","UF8uR6Z6KLc","arj7oStGLkU"}){
   var m=Pipes.media("https://www.youtube.com/watch?v="+id);
   System.out.println("LIVE subs "+m.title+" "+m.subs.size());
   if(m.subs.isEmpty())continue;
   String s=Pipes.read(m.subs.get(0).url);
   System.out.println("LIVE   "+m.subs.get(0).code+" "+m.subs.get(0).name+" auto="+m.subs.get(0).auto+" "+s.length()+" "+s.substring(0,Math.min(160,s.length())).replace("\n","/"));
   if(s.startsWith("WEBVTT"))read++;
  }
  assertTrue(read>0);
 }
 static VideoStream video(int itag,String res,String codec,MediaFormat f)throws Exception{
  var i=org.schabi.newpipe.extractor.services.youtube.ItagItem.getItag(itag);i.setCodec(codec);
  return new VideoStream.Builder().setId(""+itag).setContent("https://example.org/"+itag,true).setIsVideoOnly(true).setMediaFormat(f).setResolution(res).setItagItem(i).build();
 }
 static AudioStream audio(String id,int rate,MediaFormat f){
  return new AudioStream.Builder().setId(id).setContent("https://example.org/"+id,true).setAverageBitrate(rate).setMediaFormat(f).build();
 }
 @Test public void pairsPictureWithSound()throws Exception{
  var all=Pipes.choices(List.of(),List.of(video(248,"1080p","vp9",MediaFormat.WEBM),video(137,"1080p","avc1.640028",MediaFormat.MPEG_4),video(313,"2160p","vp9",MediaFormat.WEBM)),
   List.of(audio("a48",48,MediaFormat.M4A),audio("a128",128,MediaFormat.M4A),audio("o160",160,MediaFormat.WEBMA_OPUS)));
  assertEquals("v:2160:webm+",all.get(0).key());assertEquals("https://example.org/o160",all.get(0).sound.url);
  assertEquals("v:1080:mp4+",all.get(1).key());assertEquals("https://example.org/a128",all.get(1).sound.url);
  assertEquals("a:160:opus",all.get(2).key());assertEquals(5,all.size());
  assertSame(all.get(1),Pipes.again(all,"v:1080:mp4+"));assertSame(all.get(1),Pipes.again(all,"v:720:mp4+"));
  assertEquals(128,Pipes.again(all,"a:130:m4a").quality);
 }
 /** Contacts real services: ./gradlew :provider:test -Plive */
 @Test public void liveVideo()throws Exception{
  org.junit.Assume.assumeTrue(Boolean.getBoolean("live"));
  var m=Pipes.media("https://www.youtube.com/watch?v=aqz-KE-bpKQ");
  System.out.println("LIVE "+m.title+" channel="+m.channel+" live="+m.live+" related="+m.related.size());
  for(var c:m.play)System.out.println("LIVE   play "+c.label+" "+c.key());
  for(var c:m.save)System.out.println("LIVE   file "+c.label+" "+c.key());
  assertTrue(m.play.stream().anyMatch(c->c.video));
  assertTrue(m.save.stream().anyMatch(c->c.video&&c.quality>=1080));
  assertFalse(m.channel.isEmpty());
  for(String q:new String[]{"dokumentarni film","official music video"}){
   var f=Pipes.search("YouTube",q);System.out.println("LIVE "+q+" "+f.items.size()+" "+f.items.get(0).title+" | "+f.items.get(0).channel);
   assertTrue(f.items.stream().anyMatch(e->e.kind.equals("Snimak")&&!e.channel.isEmpty()));
  }
 }
 @Test public void smallPicturesAreFoundByTime(){
  Pipes.Frames f=new Pipes.Frames(java.util.List.of("https://a.b/0","https://a.b/1"),160,90,30,2000,5,5);
  assertArrayEquals(new int[]{0,0,0},f.at(0));
  assertArrayEquals(new int[]{0,1,1},f.at(12500));
  assertArrayEquals(new int[]{1,0,0},f.at(50000));
  assertArrayEquals("after the end",new int[]{1,4,0},f.at(900000));
  assertNull("missing sheet",new Pipes.Frames(java.util.List.of("https://a.b/0"),160,90,30,2000,5,5).at(50000));
 }
 /** Contacts real services: ./gradlew :provider:test -Plive */
 @Test public void liveChapters()throws Exception{
  org.junit.Assume.assumeTrue(Boolean.getBoolean("live"));
  Pipes.Media m=Pipes.media("https://www.youtube.com/watch?v=rfscVS0vtbw");
  System.out.println("LIVE chapters="+m.chapters.size()+" "+m.chapters.get(1).title+" at "+m.chapters.get(1).start+" frames="+m.frames.width+"x"+m.frames.height+" "+m.frames.count+" each "+m.frames.each+" sheets "+m.frames.sheets.size()+" "+m.frames.columns+"x"+m.frames.rows);
  assertTrue(m.chapters.size()>5);
  assertNotNull(m.frames.at(m.seconds*500));
 }
 @Test(expected=IllegalArgumentException.class) public void unknownProvider()throws Exception{Pipes.search("invalid","test");}
}
