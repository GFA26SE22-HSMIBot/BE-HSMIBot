package com.hsmibot.configsync.service;

import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.service.MapStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** One projection for versioning, immutable downloads and Mission target snapshots. */
@Component @RequiredArgsConstructor
public class ConfigurationDocuments {
    private final ZoneRepository zones;
    private final EndpointRepository endpoints;
    private final MapStorage storage;
    private final JsonMapper json;

    public Map<String,Object> definition(RobotMap m) {
        var map=new LinkedHashMap<String,Object>();
        map.put("mapId",m.getMapId()); map.put("mapName",m.getMapName());
        map.put("mapKey",m.getRobotMapKey()); map.put("status",m.getStatus()); map.put("frameId",m.getFrameId());
        map.put("resolution",m.getResolution()); map.put("origin",List.of(m.getOriginX(),m.getOriginY(),m.getOriginYaw()));
        map.put("width",m.getWidth()); map.put("height",m.getHeight());
        var zoneData=zones.findByMapMapIdOrderByZoneId(m.getMapId()).stream().map(z->{
            var v=new LinkedHashMap<String,Object>();
            v.put("id",z.getZoneId()); v.put("key",z.getZoneKey()); v.put("name",z.getZoneName());
            v.put("mapId",m.getMapId()); v.put("type",z.getZoneType()); v.put("frameId",z.getFrameId());
            v.put("enabled","ACTIVE".equals(z.getStatus())); v.put("wallFollowingEnabled",z.isWallFollowingEnabled());
            v.put("polygon",json.readValue(z.getBoundaryData(),Object.class)); return v;
        }).toList();
        var endpointData=endpoints.findByMapMapIdOrderByEndpointId(m.getMapId()).stream().map(e->{
            var v=new LinkedHashMap<String,Object>();
            v.put("id",e.getEndpointId()); v.put("key",e.getEndpointKey()); v.put("name",e.getEndpointName());
            v.put("mapId",m.getMapId()); v.put("type",e.getEndpointType()); v.put("frameId",e.getFrameId());
            v.put("enabled","ACTIVE".equals(e.getStatus())); v.put("x",e.getPositionX()); v.put("y",e.getPositionY());
            v.put("yaw",e.getOrientation()); return v;
        }).toList();
        var result=new LinkedHashMap<String,Object>();
        result.put("map",map); result.put("zones",zoneData); result.put("endpoints",endpointData);
        return result;
    }
    public String fingerprint(RobotMap m) {return sha(encode(definition(m)));}
    public void changed(RobotMap m,String before) {
        if(!Objects.equals(before,fingerprint(m)))m.setConfigurationVersion(Math.addExact(m.getConfigurationVersion(),1));
    }
    /** Immutable import bytes are hashed, never inferred from a display name or exported PNG. */
    public Map<String,Object> snapshotDefinition(RobotMap m) {
        var result=definition(m);
        @SuppressWarnings("unchecked") var map=(Map<String,Object>)result.get("map");
        map.put("yamlSha256",sha(storage.read(m.getBundleKey(),"map.yaml")));
        map.put("imageSha256",sha(storage.read(m.getBundleKey(),"map.pgm")));
        return result;
    }
    public String encode(Object value) {return json.writeValueAsString(normalize(value));}
    private Object normalize(Object value) {
        if(value instanceof BigDecimal d)return d.stripTrailingZeros();
        if(value instanceof Map<?,?> m){var out=new TreeMap<String,Object>();m.forEach((k,v)->out.put(k.toString(),normalize(v)));return out;}
        if(value instanceof Collection<?> c)return c.stream().map(this::normalize).toList();
        return value;
    }
    public static String sha(String value){return sha(value.getBytes(StandardCharsets.UTF_8));}
    public static String sha(byte[] value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
