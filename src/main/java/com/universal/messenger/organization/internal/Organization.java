package com.universal.messenger.organization.internal;

import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.SQLRestriction;

@Entity
@Table(name = "organizations")
@SQLRestriction("deleted_at IS NULL")
public class Organization extends BaseEntity {

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 64)
    private String slug;

    @Column(nullable = false, length = 32)
    private String plan = "FREE";

    @Column(name = "deleted_at")
    private Instant deletedAt;

    protected Organization() {
    }

    public Organization(String name, String slug) {
        this.name = name.strip();
        this.slug = slug;
    }

    public void rename(String name) {
        this.name = name.strip();
    }

    public void changeSlug(String slug) {
        this.slug = slug;
    }

    public void softDelete(Instant at) {
        this.deletedAt = at;
    }

    public String getName() {
        return name;
    }

    public String getSlug() {
        return slug;
    }

    public String getPlan() {
        return plan;
    }
}
