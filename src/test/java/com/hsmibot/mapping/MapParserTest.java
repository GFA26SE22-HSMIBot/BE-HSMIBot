package com.hsmibot.mapping;
import com.hsmibot.mapping.service.*;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.io.ByteArrayOutputStream;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
class MapParserTest {
 final MapGeometry geometry=new MapGeometry();final MapImportParser parser=new MapImportParser(geometry);
 @Test void p2AndP5AndWhitespacePixelAndSixteenBitAreSupported() throws Exception {
   assertThat(parser.pgm("P2\n# comment\n2 1\n255\n0 255\n".getBytes()).width()).isEqualTo(2);
   var bytes=new ByteArrayOutputStream();bytes.write("P5\n2 1\n255\n".getBytes());bytes.write(new byte[]{10,32});
   assertThat(parser.pgm(bytes.toByteArray()).height()).isEqualTo(1);
   bytes.reset();bytes.write("P5\n1 1\n65535\n".getBytes());bytes.write(new byte[]{(byte)255,(byte)255});
   assertThat(parser.pgm(bytes.toByteArray()).png()).isNotEmpty();
 }
 @Test void invalidPgmRejectsTruncationOversizeAndExtraSamples(){
   for(String value:List.of("P5\n2 1\n255\n","P2\n999999 999999\n255\n0","P2\n1 1\n255\n256","P2\n1 1\n255\n1 2","P3\n1 1\n255\n0"))
     assertThatThrownBy(()->parser.pgm(value.getBytes())).isInstanceOf(ApiException.class);
 }
 @Test void yamlRejectsUnsafeTagsDuplicateKeysAliasesAndMultipleDocuments(){
   for(String value:List.of("!!java.lang.Runtime {}","x: 1\nx: 2","x: &a [1]\ny: *a","x: 1\n---\ny: 2"))
     assertThatThrownBy(()->parser.yaml(value.getBytes())).isInstanceOf(ApiException.class);
 }
 @Test void rotatedOriginBoundsUsesInverseRotation(){
   var m=new RobotMap();m.setOriginX(BigDecimal.TEN);m.setOriginY(BigDecimal.TEN);m.setOriginYaw(BigDecimal.valueOf(Math.PI/2));
   m.setResolution(BigDecimal.ONE);m.setWidth(2);m.setHeight(3);
   geometry.bounds(m,new Point(BigDecimal.valueOf(8),BigDecimal.valueOf(11)));
   assertThatThrownBy(()->geometry.bounds(m,new Point(BigDecimal.valueOf(11),BigDecimal.valueOf(11)))).isInstanceOf(ApiException.class);
 }
}
