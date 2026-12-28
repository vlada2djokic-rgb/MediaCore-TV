package rs.mediacore.alpha;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.HttpsURLConnection;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.*;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.*;
import org.schabi.newpipe.extractor.channel.*;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.playlist.*;

public final class Pipes {
 /** Desktop identity: mobile pages lack the data the extractor reads. */
 public static final String USER_AGENT="Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";
 private Pipes(){}
 public static final class Entry {
  public final String title,url,kind,author,image;
  public final long seconds;
  /** Address of the author's channel, or empty. */
  public final String channel;
  public Entry(String t,String u,String k,String a,String img){this(t,u,k,a,img,-1);}
  public Entry(String t,String u,String k,String a,String img,long s){this(t,u,k,a,img,s,"");}
  public Entry(String t,String u,String k,String a,String img,long s,String c){
   title=t==null?"":t;url=u;kind=k;author=a==null?"":a;image=img;seconds=s;channel=valid(c)?c:"";
  }
 }
 public static final class Choice{
  public final String label,url,ext;
  public final boolean video,hls;
  /** Separate sound for a picture-only file, or null. Both parts are joined after download. */
  public final Choice sound;
  /** Height in pixels for video, kbps for audio, 0 when unknown. */
  public final int quality;
  public Choice(String l,String u,String e,boolean v,boolean h,int q,Choice s){
   label=l;url=u;ext=e;video=v;hls=h;quality=q;sound=s;
  }
  /** Identifies the same quality after the address expires. */
  public String key(){return (video?"v":"a")+":"+quality+":"+ext+(hls?":hls":"")+(sound==null?"":"+");}
 }
 static boolean valid(String url){
  if(url==null)return false;
  try{URI u=URI.create(url);return "https".equalsIgnoreCase(u.getScheme())&&u.getHost()!=null&&u.getUserInfo()==null;}
  catch(IllegalArgumentException e){return false;}
 }
 static class Net extends Downloader{
  @Override public Response execute(Request r)throws IOException,ReCaptchaException{
   if(!valid(r.url()))throw new IOException("HTTPS required");
   HttpsURLConnection c=(HttpsURLConnection)new URL(r.url()).openConnection();
   try{
    c.setConnectTimeout(10000);c.setReadTimeout(18000);
    c.setRequestMethod(r.httpMethod());
    c.setRequestProperty("User-Agent",USER_AGENT);
    for(Map.Entry<String,List<String>> h:r.headers().entrySet()){
     c.setRequestProperty(h.getKey(),String.join(", ",h.getValue()));
    }
    boolean partial=c.getRequestProperty("Range")!=null;
    c.setRequestProperty("Accept-Encoding",partial?"identity":"gzip");
    if(r.dataToSend()!=null){
     c.setDoOutput(true);
     try(OutputStream out=c.getOutputStream()){out.write(r.dataToSend());}
    }
    int n=c.getResponseCode();
    if(n==429)throw new ReCaptchaException("Too many requests",r.url());
    InputStream raw=n>=400?c.getErrorStream():c.getInputStream();
    ByteArrayOutputStream body=new ByteArrayOutputStream();
    if(raw!=null)try(InputStream in="gzip".equalsIgnoreCase(c.getContentEncoding())?new GZIPInputStream(raw):raw){
     byte[] b=new byte[16384];int k;
     while((k=in.read(b))!=-1){
      if(body.size()+k>16*1024*1024)throw new IOException("Response too large");
      body.write(b,0,k);
     }
    }
    Map<String,List<String>> headers=new HashMap<>(c.getHeaderFields());headers.remove(null);
    return new Response(n,c.getResponseMessage(),headers,new String(body.toByteArray(),StandardCharsets.UTF_8),c.getURL().toString());
   }finally{c.disconnect();}
  }
 }
 /** Whether the address belongs to a service that {@link #media} can read. */
 public static boolean supported(String url){
  if(!valid(url))return false;
  String h=URI.create(url).getHost().toLowerCase(Locale.ROOT);
  for(String s:new String[]{"youtube.com","youtu.be","soundcloud.com","bandcamp.com"})if(h.equals(s)||h.endsWith("."+s))return true;
  return false;
 }
 /** Names extractor failures without exposing the library to the app: unavailable, captcha or empty. */
 public static String reason(Throwable e){
  if(e instanceof org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException)return "unavailable";
  return e instanceof ReCaptchaException?"captcha":"";
 }
 private static boolean ready;
 private static synchronized void init(){if(!ready){NewPipe.init(new Net());ready=true;}}
 /** One page of results. {@link #more} loads the next one and is null at the end. */
 public static final class Found{
  public final String name;
  public final List<Entry> items;
  public final More more;
  public Found(String n,List<Entry> i,More m){name=n==null?"":n;items=i;more=m;}
 }
 public interface More{Found load()throws Exception;}
 private interface Pager{ListExtractor.InfoItemsPage<? extends InfoItem> load(Page page)throws Exception;}
 private static Found page(String name,List<? extends InfoItem> items,Page next,Pager pager){
  return new Found(name,collect(items),!Page.isValid(next)?null:()->{
   var p=pager.load(next);
   return page(name,p.getItems(),p.getNextPage(),pager);
  });
 }
 static List<Entry> collect(List<? extends InfoItem> source){
  Map<String,Entry> map=new LinkedHashMap<>();
  for(InfoItem i:source){
   if(!valid(i.getUrl()))continue;
   String type=i instanceof StreamInfoItem?"Snimak":i instanceof ChannelInfoItem?"Kanal":i instanceof PlaylistInfoItem?"Lista":"";
   if(type.isEmpty())continue;
   String image="";
   for(Image im:i.getThumbnails())if(valid(im.getUrl())){image=im.getUrl();if(im.getWidth()>=180)break;}
   // The same video has one address, so saved items are recognized everywhere.
   String url=i.getUrl().replace("https://music.youtube.com/watch","https://www.youtube.com/watch");
   map.put(url,new Entry(i.getName(),url,type,i instanceof StreamInfoItem?((StreamInfoItem)i).getUploaderName():"",image,i instanceof StreamInfoItem?((StreamInfoItem)i).getDuration():-1,i instanceof StreamInfoItem?((StreamInfoItem)i).getUploaderUrl():""));
  }
  return new ArrayList<>(map.values());
 }
 /** What a page address holds: Snimak, Kanal or Lista. Works without the network. */
 public static String kind(String url){
  init();
  try{
   switch(NewPipe.getServiceByUrl(url).getLinkTypeByUrl(url)){case CHANNEL:return "Kanal";case PLAYLIST:return "Lista";default:return "Snimak";}
  }catch(Exception e){return "Snimak";}
 }
 public static final String SONGS="YouTube Music";
 public static Found search(String provider,String query)throws Exception{
  init();
  StreamingService s;
  switch(provider){
   case "YouTube":s=ServiceList.YouTube;break;
   case "SoundCloud":s=ServiceList.SoundCloud;break;
   case "Bandcamp":s=ServiceList.Bandcamp;break;
   // Official recordings only, without covers and reuploads.
   case SONGS:s=ServiceList.YouTube;break;
   default:throw new IllegalArgumentException();
  }
  var extractor=provider.equals(SONGS)?s.getSearchExtractor(query,List.of("music_songs"),""):s.getSearchExtractor(query);extractor.fetchPage();
  SearchInfo info=SearchInfo.getInfo(extractor);
  return page("",info.getRelatedItems(),info.getNextPage(),extractor::getPage);
 }
 public static Found open(Entry e)throws Exception{
  init();
  StreamingService service=NewPipe.getServiceByUrl(e.url);
  if(e.kind.equals("Lista")){
   PlaylistInfo list=PlaylistInfo.getInfo(service,e.url);
   return page(list.getName(),list.getRelatedItems(),list.getNextPage(),p->PlaylistInfo.getMoreItems(service,e.url,p));
  }
  ChannelInfo channel=ChannelInfo.getInfo(e.url);
  if(channel.getTabs().isEmpty())return new Found(channel.getName(),Collections.emptyList(),null);
  var handler=channel.getTabs().get(0);
  ChannelTabInfo tab=ChannelTabInfo.getInfo(service,handler);
  return page(channel.getName(),tab.getRelatedItems(),tab.getNextPage(),p->ChannelTabInfo.getMoreItems(service,handler,p));
 }
 /** Everything the app needs to play or download one item. */
 public static final class Media{
  public final String title,author,image,channel;
  public final long seconds;
  public final boolean live;
  /** Related items the source suggests after this one. */
  public final List<Entry> related;
  /** Can be played directly, best first. */
  public final List<Choice> play;
  /** Can be saved: video from the highest resolution, then audio from the highest bitrate. */
  public final List<Choice> save;
  public final List<Sub> subs;
  public final List<Chapter> chapters;
  /** Pictures shown while the video is searched, or null. */
  public final Frames frames;
  Media(String t,String a,String i,String c,long s,boolean l,List<Entry> r,List<Choice> p,List<Choice> d,List<Sub> u,List<Chapter> h,Frames f){chapters=h;frames=f;title=t;author=a;image=i;channel=valid(c)?c:"";seconds=s;live=l;related=r;play=p;save=d;subs=u;}
 }
 /** A named part of a video. The start is in milliseconds. */
 public static final class Chapter{
  public final String title;
  public final long start;
  public Chapter(String t,long s){title=t;start=s;}
 }
 /** Small pictures of the whole video, several on each sheet. */
 public static final class Frames{
  public final List<String> sheets;
  public final int width,height,count,columns,rows;
  /** Milliseconds between two pictures. */
  public final int each;
  public Frames(List<String> s,int w,int h,int n,int e,int c,int r){sheets=s;width=w;height=h;count=n;each=e;columns=c;rows=r;}
  /** Sheet, column and row of the picture at a time, or null. */
  public int[] at(long ms){
   if(each<1||count<1||columns<1||rows<1)return null;
   int i=(int)Math.max(0,Math.min(ms/each,count-1)),sheet=i/(columns*rows),rest=i%(columns*rows);
   return sheet<sheets.size()?new int[]{sheet,rest%columns,rest/columns}:null;
  }
 }
 static List<Chapter> chapters(List<StreamSegment> all){
  List<Chapter> out=new ArrayList<>();
  if(all!=null)for(StreamSegment s:all)if(s.getTitle()!=null&&!s.getTitle().isBlank())out.add(new Chapter(s.getTitle().trim(),s.getStartTimeSeconds()*1000L));
  // One part is the whole video.
  return out.size()<2?new ArrayList<>():out;
 }
 /** The largest pictures that are still small enough for a television with little memory. */
 static Frames frames(List<Frameset> all){
  Frameset best=null;
  if(all!=null)for(Frameset f:all)if(f.getFrameWidth()<=320&&f.getDurationPerFrame()>0&&!f.getUrls().isEmpty()&&f.getUrls().stream().allMatch(Pipes::valid)&&(best==null||f.getFrameWidth()>best.getFrameWidth()))best=f;
  return best==null?null:new Frames(best.getUrls(),best.getFrameWidth(),best.getFrameHeight(),best.getTotalCount(),best.getDurationPerFrame(),best.getFramesPerPageX(),best.getFramesPerPageY());
 }
 /** Subtitles in one language, as a WebVTT file. */
 public static final class Sub{
  public final String code,name,url;
  /** Written by speech recognition. */
  public final boolean auto;
  public Sub(String c,String n,String u,boolean a){code=c;name=n;url=u;auto=a;}
 }
 /** Subtitles written by people come before automatic ones. */
 static List<Sub> subs(List<SubtitlesStream> all){
  List<Sub> out=new ArrayList<>();
  for(boolean auto:new boolean[]{false,true})for(SubtitlesStream s:all){
   if(s.isAutoGenerated()!=auto||!s.isUrl()||!valid(s.getContent()))continue;
   String url=s.getContent().replaceFirst("([?&]fmt=)[a-z0-9]+","$1vtt");
   if(!url.contains("fmt=vtt"))continue;
   if(out.stream().noneMatch(o->o.code.equals(s.getLanguageTag())))out.add(new Sub(s.getLanguageTag(),s.getDisplayLanguageName(),url,auto));
  }
  return out;
 }
 /** Reads a small text file from a source. */
 public static String read(String url)throws Exception{
  init();
  Response r=NewPipe.getDownloader().get(url);
  if(r.responseCode()!=200)throw new IOException("HTTP "+r.responseCode());
  return r.responseBody();
 }
 public static Media media(String url)throws Exception{
  init();
  StreamInfo info=StreamInfo.getInfo(url);
  String image="";int width=-1;
  for(Image im:info.getThumbnails())if(valid(im.getUrl())&&im.getWidth()>width&&im.getWidth()<=1280){image=im.getUrl();width=im.getWidth();}
  boolean live=info.getStreamType()==StreamType.LIVE_STREAM||info.getStreamType()==StreamType.AUDIO_LIVE_STREAM;
  List<Choice> save=live?new ArrayList<>():choices(info.getVideoStreams(),info.getVideoOnlyStreams(),info.getAudioStreams());
  List<Choice> play=new ArrayList<>();
  if(valid(info.getHlsUrl()))play.add(new Choice("Adaptivni video",info.getHlsUrl(),"m3u8",true,true,0,null));
  for(Choice c:live?choices(info.getVideoStreams(),Collections.emptyList(),info.getAudioStreams()):save)if(c.sound==null)play.add(c);
  List<Entry> related=info.getRelatedItems()==null?new ArrayList<>():collect(info.getRelatedItems());
  return new Media(info.getName(),info.getUploaderName(),image,info.getUploaderUrl(),info.getDuration(),live,related,play,save,subs(info.getSubtitles()),live?new ArrayList<>():chapters(info.getStreamSegments()),live?null:frames(info.getPreviewFrames()));
 }
 /** Sound without conversion: a ready MP3, otherwise M4A, which every phone decodes. */
 public static Choice sound(List<Choice> all){
  Choice any=null,aac=null;
  for(Choice c:all)if(!c.video){
   if(c.ext.equals("mp3"))return c;
   if(aac==null&&c.ext.equals("m4a"))aac=c;
   if(any==null)any=c;
  }
  return aac!=null?aac:any;
 }
 /** Highest resolution up to the limit. MP4 comes first because H.264 plays on every phone. */
 public static Choice picture(List<Choice> all,int limit){
  Choice any=null,last=null;
  for(Choice c:all)if(c.video){
   last=c;
   if(c.quality<1||c.quality>limit)continue;
   if(c.ext.equals("mp4"))return c;
   if(any==null)any=c;
  }
  return any!=null?any:last;
 }
 /** Wish used when a whole list is saved and the formats of its items are not known yet. */
 public static final String ANY_SOUND="auto:a";
 public static String anyPicture(int limit){return "auto:v:"+limit;}
 /** Finds the wanted quality again with a fresh address, or the closest one of the same kind. */
 public static Choice again(List<Choice> all,String key){
  if(key.equals(ANY_SOUND))return sound(all);
  if(key.equals("auto:m4a")||key.equals("auto:opus")){
   for(Choice c:all)if(!c.video&&key.equals("auto:"+c.ext))return c;
   return sound(all);
  }
  if(key.startsWith("auto:v:"))return picture(all,Integer.parseInt(key.substring(7)));
  Choice near=null;
  boolean video=key.startsWith("v");
  int wanted=0;
  try{wanted=Integer.parseInt(key.split(":")[1].replace("+",""));}catch(RuntimeException ignored){}
  for(Choice c:all){
   if(c.key().equals(key))return c;
   if(c.video==video&&(near==null||Math.abs(c.quality-wanted)<Math.abs(near.quality-wanted)))near=c;
  }
  return near;
 }
 /**
  * YouTube serves picture and sound apart, so each resolution is paired with sound that fits the
  * same container: H.264 with AAC in MP4 (plays everywhere), otherwise VP9 with Opus in WebM.
  */
 static List<Choice> choices(List<VideoStream> muxed,List<VideoStream> silent,List<AudioStream> sounds){
  List<Choice> audio=new ArrayList<>();
  for(AudioStream s:sounds){
   if(!usable(s))continue;
   AudioTrackType track=s.getAudioTrackType();
   if(track!=null&&track!=AudioTrackType.ORIGINAL)continue;
   String ext=extension(s,"m4a");
   int rate=Math.max(0,s.getAverageBitrate());
   Choice c=new Choice((rate>0?rate+" kbps":"Audio")+" • "+name(ext),s.getContent(),ext,false,hls(s),rate,null);
   if(audio.stream().noneMatch(o->o.key().equals(c.key())))audio.add(c);
  }
  audio.sort((a,b)->b.quality-a.quality);
  Choice aac=first(audio,"m4a"),opus=first(audio,"opus");
  Map<Integer,Choice> video=new TreeMap<>(Collections.reverseOrder());
  for(VideoStream s:muxed)if(usable(s)){
   int h=height(s);String ext=extension(s,"mp4");
   video.putIfAbsent(h,new Choice((h>0?h+"p":"Video")+" • "+name(ext),s.getContent(),ext,true,hls(s),h,null));
  }
  for(boolean h264:new boolean[]{true,false})for(VideoStream s:silent){
   if(!usable(s)||hls(s))continue;
   String codec=String.valueOf(s.getCodec());
   boolean match=h264?codec.startsWith("avc1"):codec.startsWith("vp9")||codec.startsWith("vp09");
   Choice sound=h264?aac:opus;
   int h=height(s);
   if(!match||sound==null||sound.hls||video.containsKey(h))continue;
   String ext=h264?"mp4":"webm";
   video.put(h,new Choice(h+"p • "+name(ext),s.getContent(),ext,true,false,h,sound));
  }
  List<Choice> result=new ArrayList<>(video.values());
  result.addAll(audio);
  return result;
 }
 private static Choice first(List<Choice> all,String ext){for(Choice c:all)if(c.ext.equals(ext))return c;return null;}
 private static boolean hls(Stream s){return s.getDeliveryMethod()==DeliveryMethod.HLS;}
 private static boolean usable(Stream s){
  return s.isUrl()&&valid(s.getContent())&&(hls(s)||s.getDeliveryMethod()==DeliveryMethod.PROGRESSIVE_HTTP);
 }
 private static String extension(Stream s,String fallback){
  MediaFormat f=s.getFormat();
  return f==null?fallback:f==MediaFormat.WEBMA_OPUS||f==MediaFormat.OPUS?"opus":f.getSuffix();
 }
 private static String name(String ext){return ext.toUpperCase(Locale.ROOT);}
 private static int height(VideoStream s){
  java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\d+)p").matcher(String.valueOf(s.getResolution()));
  return m.find()?Integer.parseInt(m.group(1)):0;
 }
}
