package com.vekalet.user;

public enum RoleName {
    TEAM_LEAD("Takım Lideri"),
    PO("Product Owner"),
    USER("Standart Kullanıcı");

    private final String displayName;

    RoleName(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
