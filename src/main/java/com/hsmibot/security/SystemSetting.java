package com.hsmibot.security;
import jakarta.persistence.*;
import lombok.*;
@Getter @Setter @NoArgsConstructor @Entity @Table(name="system_setting")
public class SystemSetting {
    @Id @Column(name="setting_key",length=100) private String key;
    @Column(name="setting_value",nullable=false,length=1000) private String value;
    @Version private long revision;
}
