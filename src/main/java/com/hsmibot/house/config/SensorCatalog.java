package com.hsmibot.house.config;
import java.math.BigDecimal;
import java.util.*;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import static com.hsmibot.house.service.HouseAccess.error;
@Component @ConfigurationProperties("app.house.sensors")
public class SensorCatalog {
 private Map<String,Metric> metrics=new LinkedHashMap<>();
 public Map<String,Metric> getMetrics(){return metrics;}
 public void setMetrics(Map<String,Metric> value){metrics=value;}
 @Schema(name="SensorMetric")
 public record Metric(@Schema(description="Đơn vị phần cứng đã xác nhận") String unit,
   @Schema(description="Loại cảm biến") String sensorType,
   @Schema(description="Giới hạn đo thấp nhất") BigDecimal minimum,
   @Schema(description="Giới hạn đo cao nhất") BigDecimal maximum) {}
 public Metric require(String key) {
   var m=metrics.get(key);
   if(m==null||m.unit()==null||m.sensorType()==null||m.minimum()==null||m.maximum()==null||m.minimum().compareTo(m.maximum())>=0)
     throw error(409,"SENSOR_METRIC_NOT_CONFIGURED","Chỉ số chưa có thông số phần cứng hợp lệ.");
   return m;
 }
}
