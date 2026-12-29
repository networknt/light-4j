package com.networknt.security;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.networknt.config.schema.ArrayField;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.StringField;

import java.util.List;

public class UnifiedPathPrefixAuth {

    // Position before blank policies were removed. Programmatic rules have no source index.
    @JsonIgnore
    int sourceIndex = -1;

    public int sourceIndexOr(int fallback) {
        return sourceIndex >= 0 ? sourceIndex : fallback;
    }

    @StringField(configFieldName = "prefix")
    String prefix;

    @BooleanField(configFieldName = "basic")
    boolean basic;

    @BooleanField(configFieldName = "jwt")
    boolean jwt;

    @BooleanField(configFieldName = "sjwt")
    boolean sjwt;

    @BooleanField(configFieldName = "swt")
    boolean swt;

    @BooleanField(configFieldName = "apikey")
    boolean apikey;

    @StringField(configFieldName = "hmacProfile")
    String hmacProfile;

    @ArrayField(configFieldName = "jwkServiceIds", items = String.class)
    List<String> jwkServiceIds;

    @ArrayField(configFieldName = "sjwkServiceIds", items = String.class)
    List<String> sjwkServiceIds;

    @ArrayField(configFieldName = "swtServiceIds", items = String.class)
    List<String> swtServiceIds;

    @StringField(configFieldName = "swtHeaderServiceId")
    String swtHeaderServiceId;

    public String getPrefix() {
        return prefix;
    }

    public void setPrefix(String prefix) {
        this.prefix = prefix;
    }

    public boolean isBasic() {
        return basic;
    }

    public void setBasic(boolean basic) {
        this.basic = basic;
    }

    public boolean isJwt() {
        return jwt;
    }

    public void setJwt(boolean jwt) {
        this.jwt = jwt;
    }

    public boolean isSjwt() {
        return sjwt;
    }

    public void setSjwt(boolean sjwt) {
        this.sjwt = sjwt;
    }

    public boolean isSwt() {
        return swt;
    }

    public void setSwt(boolean swt) {
        this.swt = swt;
    }

    public boolean isApikey() {
        return apikey;
    }

    public void setApikey(boolean apikey) {
        this.apikey = apikey;
    }

    public String getHmacProfile() {
        return hmacProfile;
    }

    public void setHmacProfile(String hmacProfile) {
        this.hmacProfile = hmacProfile;
    }

    public List<String> getJwkServiceIds() {
        return jwkServiceIds;
    }

    public void setJwkServiceIds(List<String> jwkServiceIds) {
        this.jwkServiceIds = jwkServiceIds;
    }

    public List<String> getSwtServiceIds() {
        return swtServiceIds;
    }

    public void setSwtServiceIds(List<String> swtServiceIds) {
        this.swtServiceIds = swtServiceIds == null ? null : swtServiceIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::strip)
                .toList();
    }

    public String getSwtHeaderServiceId() {
        return swtHeaderServiceId;
    }

    public void setSwtHeaderServiceId(String swtHeaderServiceId) {
        this.swtHeaderServiceId = swtHeaderServiceId;
    }

    public List<String> getSjwkServiceIds() {
        return sjwkServiceIds;
    }

    public void setSjwkServiceIds(List<String> sjwkServiceIds) {
        this.sjwkServiceIds = sjwkServiceIds;
    }
}
