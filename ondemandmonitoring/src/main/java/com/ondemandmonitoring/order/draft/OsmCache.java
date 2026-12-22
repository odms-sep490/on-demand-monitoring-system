package com.ondemandmonitoring.order.draft;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnExpression(
    "${odms.objects.admin-enabled:false} or ${odms.objects.wizard-enabled:false}")
public class OsmCache {
  record Entry(byte[] payload, Instant fetched, Instant fresh, Instant expires) {
    OsmFeatures.Data read() {
      try {
        return OsmFeatures.JSON.readValue(payload, OsmFeatures.Data.class);
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  private final JdbcTemplate db;
  private final long memory, disk;
  private final Map<String, Entry> local = new LinkedHashMap<>(32, .75f, true);
  private long used;

  public OsmCache(
      JdbcTemplate db,
      @Value("${OSM_CACHE_MEMORY_MB:32}") int memory,
      @Value("${OSM_CACHE_DISK_MB:200}") int disk) {
    this.db = db;
    this.memory = memory * 1048576L;
    this.disk = disk * 1048576L;
  }

  private synchronized void put(String key, Entry entry) {
    var prev = local.put(key, entry);
    used += entry.payload.length - (prev == null ? 0 : prev.payload.length);
    var iter = local.values().iterator();
    while (used > memory && iter.hasNext()) {
      used -= iter.next().payload.length;
      iter.remove();
    }
  }

  synchronized Entry load(String key, Instant now) {
    var hit = local.get(key);
    if (hit != null && now.isBefore(hit.fetched.plusSeconds(1800)) && now.isBefore(hit.expires))
      return hit;
    var rows =
        db.query(
            "update osm_geometry_cache set last_access=now() where cell_key=? and expires_at>?"
                + " returning payload,fetched_at,fresh_until,expires_at",
            (rs, n) ->
                new Entry(
                    rs.getBytes(1),
                    rs.getTimestamp(2).toInstant(),
                    rs.getTimestamp(3).toInstant(),
                    rs.getTimestamp(4).toInstant()),
            key,
            java.sql.Timestamp.from(now));
    if (rows.isEmpty()) return null;
    var entry = rows.getFirst();
    if (now.isBefore(entry.fetched.plusSeconds(1800))) put(key, entry);
    return entry;
  }

  synchronized Entry save(String key, OsmFeatures.Data data, Instant now) {
    byte[] bytes;
    try {
      bytes = OsmFeatures.JSON.writeValueAsBytes(data);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
    boolean empty = data.features().isEmpty();
    var entry =
        new Entry(
            bytes,
            now,
            now.plusSeconds(empty ? 900 : data.complete() ? 86400 : 900),
            now.plusSeconds(empty ? 900 : 604800));
    db.update(
        """
insert into osm_geometry_cache(cell_key,payload,fetched_at,fresh_until,expires_at,complete,object_count)
values (?,?,?,?,?,?,?) on conflict(cell_key) do update set payload=excluded.payload,fetched_at=excluded.fetched_at,
fresh_until=excluded.fresh_until,expires_at=excluded.expires_at,complete=excluded.complete,
object_count=excluded.object_count,last_access=now()
""",
        key,
        bytes,
        java.sql.Timestamp.from(now),
        java.sql.Timestamp.from(entry.fresh),
        java.sql.Timestamp.from(entry.expires),
        data.complete(),
        data.features().size());
    put(key, entry);
    cleanup();
    return entry;
  }

  @Scheduled(cron = "${OSM_CACHE_CLEANUP_CRON:0 0 3 * * *}", zone = "Asia/Ho_Chi_Minh")
  public synchronized void cleanup() {
    db.update("delete from osm_geometry_cache where expires_at<=now()");
    db.update(
        """
delete from osm_geometry_cache where cell_key in
(select cell_key from (select cell_key,sum(bytes) over(order by last_access desc,cell_key) total from osm_geometry_cache) s where total>?)
""",
        disk);
    var it = local.values().iterator();
    var now = Instant.now();
    while (it.hasNext()) {
      var e = it.next();
      if (!now.isBefore(e.expires) || !now.isBefore(e.fetched.plusSeconds(1800))) {
        used -= e.payload.length;
        it.remove();
      }
    }
  }

  public Map<String, Object> stats() {
    return db.queryForMap(
        "select count(*) cells,coalesce(sum(bytes),0) bytes,coalesce(sum(object_count),0)"
            + " objects,count(*) filter(where not complete) partial,max(fetched_at) latest from"
            + " osm_geometry_cache");
  }
}
