package com.ondemandmonitoring.order.objectservice;

import static com.ondemandmonitoring.order.objectservice.ChecklistRuleService.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistContract.LIMITS;
import com.ondemandmonitoring.common.exception.*;
import jakarta.validation.constraints.*;
import java.util.*;

/** Same group key shares files. Different keys require disjoint sets of files. */
public final class EvidencePlan {
  private EvidencePlan() {}
  public enum Media { IMAGE, VIDEO, IMAGE_AND_VIDEO, IMAGE_OR_VIDEO }
  public enum Angle { FREE, SUGGESTED, REQUIRED }
  public record Group(String key, Media media, Range images, Range videos, Range seconds,
                      Angle angle, Set<String> angles, int perPoint, boolean sharePoints,
                      boolean continuous, int segmentSeconds) {}
  public record Input(@NotBlank @Size(max=48) String key, Media media,
      @Min(0) @Max(50) Integer images,@Min(0) @Max(5) Integer videos,
      @Min(0) @Max(300) Integer seconds,@Size(max=50) Set<@NotBlank @Size(max=48) String> angles,
      @Size(max=5) Map<String,ChecklistContract.Intent> intents) {
    public Input(String key,Media media,Integer images,Integer videos,Integer seconds,Set<String> angles) {
      this(key,media,images,videos,seconds,angles,null);
    }
    public Input {
      if(angles!=null) angles=new TreeSet<>(angles);
      var fields=new TreeMap<String,ChecklistContract.Intent>();
      if(intents!=null) fields.putAll(intents);
      String[] names={"images","videos","seconds","media","angles"};
      Object[] values={images,videos,seconds,media,angles};
      for(int i=0;i<names.length;i++) {
        var expected=values[i]==null?ChecklistContract.Intent.DEFAULT:ChecklistContract.Intent.CUSTOMER_SET;
        fields.putIfAbsent(names[i],expected);
        if((fields.get(names[i])==ChecklistContract.Intent.CUSTOMER_SET)!=(values[i]!=null))
          throw new IllegalArgumentException("Inconsistent evidence intent");
      }
      if(fields.size()!=names.length) throw new IllegalArgumentException("Unknown evidence field");
      intents=Collections.unmodifiableMap(fields);
    }
  }
  public record Requirement(long ruleId,Group group,List<UUID> points,boolean separate) {
    public Requirement(long ruleId,Group group,List<UUID> points) { this(ruleId,group,points,false); }
  }
  public record Resolved(String key,List<Long> ruleIds,Media mode,Media selected,Range images,
      Range videos,Range seconds,Set<String> requiredAngles,Set<String> suggestedAngles,
      Set<String> angles,Map<UUID,Integer> points,boolean sharePoints,boolean continuous,
      int segmentSeconds,Totals totals,List<String> issues) {}
  public record Plan(List<Resolved> groups,Totals totals,List<String> issues) {}
  public record Totals(int images,int videos,int seconds) {
    static final Totals ZERO=new Totals(0,0,0);
    public Totals plus(Totals t) {
      return new Totals(images+t.images,videos+t.videos,seconds+t.seconds);
    }
    public List<String> limits(String level) {
      var issues=new ArrayList<String>();
      boolean order=level.equals("ORDER"), item=level.equals("ITEM");
      check(images,order?LIMITS.imagesPerOrder():item?LIMITS.imagesPerItem():LIMITS.imagesPerObject(),"IMAGES",issues);
      check(videos,order?LIMITS.videosPerOrder():item?LIMITS.videosPerItem():LIMITS.videosPerObject(),"VIDEOS",issues);
      if(order) check(seconds,LIMITS.secondsPerOrder(),"SECONDS",issues);
      return issues;
    }
    private void check(int n,ChecklistContract.Threshold t,String key,List<String> issues) {
      if(n>t.max()) issues.add(key+"_LIMIT");
      else if(n>t.warning()) issues.add(key+"_WARNING");
    }
  }

  private static void require(boolean value) {
    if (!value) throw new ApiException(ErrorCode.INVALID_REQUEST,"Nhóm bằng chứng không hợp lệ.");
  }

  static List<Group> groups(Policy policy,String media) {
    if(policy.groups()!=null && !policy.groups().isEmpty()) return policy.groups();
    boolean video=media.equals("VIDEO");
    return List.of(new Group("MAIN",video?Media.VIDEO:Media.IMAGE,video?null:policy.count(),
        video?policy.count():null,policy.seconds(),Angle.FREE,Set.of(),0,false,video,0));
  }

  static void validate(List<Group> groups) {
    if(groups==null) return;
    require(groups.size()<=LIMITS.groupsPerItem().max());
    Set<String> keys=new HashSet<>();
    for(Group g:groups) {
      require(g!=null && g.key()!=null && g.key().matches("[A-Z0-9_]{1,48}") && keys.add(g.key())
          && g.media()!=null && g.angle()!=null && g.angles()!=null && g.angles().size()<=50
          && g.angles().stream().allMatch(s->s!=null && !s.isBlank() && s.length()<=48)
          && (g.angle()==Angle.FREE)==g.angles().isEmpty());
      require((g.media()!=Media.VIDEO)==(g.images()!=null)
          && (g.media()!=Media.IMAGE)==(g.videos()!=null)
          && (g.seconds()!=null)==(g.videos()!=null));
      if(g.images()!=null) g.images().check(50);
      if(g.videos()!=null) {
        g.videos().check(5);
        g.seconds().check(300);
      }
      require(g.perPoint()>=0 && (g.perPoint()==0 || g.images()!=null && g.perPoint()<=g.images().max())
          && g.segmentSeconds()>=0 && (g.seconds()==null?g.segmentSeconds()==0 && !g.continuous()
          :g.segmentSeconds()<=g.seconds().max()));
      if(g.angle()==Angle.REQUIRED && g.images()!=null) require(g.angles().size()<=g.images().max());
    }
  }

  static Plan resolve(List<Requirement> sources,List<Input> edits) {
    var changes=new HashMap<String,Input>();
    for(var input:edits) require(changes.put(input.key(),input)==null);
    Map<String,List<Requirement>> byKey=new TreeMap<>();
    for(var source:sources) byKey.computeIfAbsent(source.group().key(),k->new ArrayList<>()).add(source);
    var result=new ArrayList<Resolved>();
    var total=Totals.ZERO;
    for(var entry:byKey.entrySet()) {
      var group=merge(entry.getKey(),entry.getValue(),changes.remove(entry.getKey()));
      result.add(group);
      total=total.plus(group.totals());
    }
    require(changes.isEmpty());
    var issues=total.limits("ITEM");
    if(result.size()>LIMITS.groupsPerItem().max()) issues.add("GROUP_LIMIT");
    return new Plan(result,total,issues);
  }

  private static Range intersect(Range a,Range b) {
    if(a==null) return b;
    if(b==null) return a;
    return new Range(Math.max(a.min(),b.min()),Math.max(a.standard(),b.standard()),Math.min(a.max(),b.max()));
  }

  private static Range floor(Range r,int min) {
    if(r==null) return null;
    int lower=Math.max(min,r.min());
    return new Range(lower,Math.max(lower,Math.min(r.standard(),r.max())),r.max());
  }

  private static int amount(Range r,Integer requested,String field,List<String> errors) {
    if(r==null) return 0;
    int n=requested==null?r.standard():requested;
    if(r.min()>r.max()) errors.add(field+"_CONFLICT");
    else if(n<r.min() || n>r.max()) errors.add(field+"_RANGE");
    return n;
  }

  private static Resolved merge(String key,List<Requirement> sources,Input edit) {
    if(edit==null) edit=new Input(key,null,null,null,null,null);
    Range images=null,videos=null,seconds=null;
    var required=new TreeSet<String>();
    var suggested=new TreeSet<String>();
    var points=new TreeMap<UUID,Integer>();
    var errors=new ArrayList<String>();
    boolean share=true,continuous=false,image=false,video=false;
    int segment=0;
    for(var source:sources) {
      Group g=source.group();
      image|=g.media()==Media.IMAGE || g.media()==Media.IMAGE_AND_VIDEO;
      video|=g.media()==Media.VIDEO || g.media()==Media.IMAGE_AND_VIDEO;
      images=intersect(images,g.images());
      videos=intersect(videos,g.videos());
      seconds=intersect(seconds,g.seconds());
      if(g.angle()==Angle.REQUIRED) required.addAll(g.angles());
      if(g.angle()==Angle.SUGGESTED) suggested.addAll(g.angles());
      if(g.perPoint()>0) {
        if(source.points().isEmpty()) errors.add("POI_MISSING");
        share&=g.sharePoints() && !source.separate();
        for(UUID id:source.points()) points.merge(id,g.perPoint(),Math::max);
      }
      continuous|=g.continuous();
      segment=Math.max(segment,g.segmentSeconds());
    }
    suggested.removeAll(required);
    Media mode=image&&video?Media.IMAGE_AND_VIDEO:image?Media.IMAGE:video?Media.VIDEO:Media.IMAGE_OR_VIDEO;
    Media selected=mode;
    if(mode==Media.IMAGE_OR_VIDEO) {
      selected=edit.media();
      if(selected!=Media.IMAGE && selected!=Media.VIDEO) {
        errors.add("CHOOSE_MEDIA");
        selected=null;
      }
    } else if(edit.media()!=null && edit.media()!=mode) errors.add("MEDIA_CONFLICT");
    var angles=edit.angles()==null?new TreeSet<>(required):new TreeSet<>(edit.angles());
    if(!angles.containsAll(required)) errors.add("ANGLE_MISSING");
    require(angles.stream().allMatch(a->required.contains(a)||suggested.contains(a)));
    if(points.size()>LIMITS.pointsPerItem().max()) errors.add("POINT_LIMIT");
    int pointMin=share?points.values().stream().mapToInt(i->i).max().orElse(0)
        :points.values().stream().mapToInt(i->i).sum();
    images=floor(images,Math.max(pointMin,angles.size()));
    seconds=floor(seconds,segment);
    boolean useImages=selected==Media.IMAGE || selected==Media.IMAGE_AND_VIDEO;
    boolean useVideos=selected==Media.VIDEO || selected==Media.IMAGE_AND_VIDEO;
    if(!useImages && selected!=null && !points.isEmpty()) errors.add("POI_IMAGES");
    int n=useImages?amount(images,edit.images(),"IMAGES",errors):0;
    int clips=useVideos?amount(videos,edit.videos(),"VIDEOS",errors):0;
    int duration=useVideos?amount(seconds,edit.seconds(),"SECONDS",errors):0;
    return new Resolved(key,sources.stream().map(Requirement::ruleId).sorted().toList(),mode,selected,
        images,videos,seconds,required,suggested,angles,points,share,continuous,segment,
        new Totals(n,clips,clips*duration),errors.stream().distinct().toList());
  }
}
