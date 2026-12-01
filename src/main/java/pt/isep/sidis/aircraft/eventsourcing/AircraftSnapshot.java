package pt.isep.sidis.aircraft.eventsourcing;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Periodic snapshot of an Aircraft aggregate stream, stored every N events
 * (Group 8: N = 5 + (8 mod 7) = 6 events) to bound replay cost.
 */
@Entity
@Table(name = "aircraft_snapshots")
public class AircraftSnapshot {

    @Id
    @Column(name = "stream_id", length = 30, nullable = false)
    private String streamId;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "state_json", columnDefinition = "TEXT", nullable = false)
    private String stateJson;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AircraftSnapshot() {
    }

    public AircraftSnapshot(String streamId, long version, String stateJson, Instant updatedAt) {
        this.streamId = streamId != null ? streamId.toUpperCase() : null;
        this.version = version;
        this.stateJson = stateJson;
        this.updatedAt = updatedAt != null ? updatedAt : Instant.now();
    }

    public String getStreamId() { return streamId; }
    public void setStreamId(String streamId) { this.streamId = streamId != null ? streamId.toUpperCase() : null; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
    public String getStateJson() { return stateJson; }
    public void setStateJson(String stateJson) { this.stateJson = stateJson; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
