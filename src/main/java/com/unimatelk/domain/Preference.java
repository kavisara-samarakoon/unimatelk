package com.unimatelk.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.ColumnTransformer;

@Entity
@Table(name = "preferences")
public class Preference {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(optional = false)
    @JoinColumn(name="user_id", unique = true, nullable = false)
    private AppUser user;

    // Signed TINYINT columns, with Integer JDBC binding to avoid narrowing values before MySQL validates them.
    @Column(name = "sleep_schedule", columnDefinition = "TINYINT")
    private Integer sleepSchedule;   // 1 early .. 5 late

    @Column(name = "cleanliness", columnDefinition = "TINYINT")
    private Integer cleanliness;     // 1 low .. 5 high

    @Column(name = "noise_tolerance", columnDefinition = "TINYINT")
    private Integer noiseTolerance;  // 1 quiet .. 5 loud ok

    @Column(name = "guests", columnDefinition = "TINYINT")
    private Integer guests;          // 1 never .. 5 often ok

    @Column(name = "smoking_ok")
    @ColumnTransformer(read = "CASE WHEN smoking_ok IN (0, 1) THEN smoking_ok END")
    private Boolean smokingOk;

    @Column(name = "drinking_ok")
    @ColumnTransformer(read = "CASE WHEN drinking_ok IN (0, 1) THEN drinking_ok END")
    private Boolean drinkingOk;

    @Column(name = "introvert", columnDefinition = "TINYINT")
    private Integer introvert;       // 1 intro .. 5 extro

    public Long getId() { return id; }
    public AppUser getUser() { return user; }
    public void setUser(AppUser user) { this.user = user; }

    public Integer getSleepSchedule() { return sleepSchedule; }
    public void setSleepSchedule(Integer sleepSchedule) { this.sleepSchedule = sleepSchedule; }

    public Integer getCleanliness() { return cleanliness; }
    public void setCleanliness(Integer cleanliness) { this.cleanliness = cleanliness; }

    public Integer getNoiseTolerance() { return noiseTolerance; }
    public void setNoiseTolerance(Integer noiseTolerance) { this.noiseTolerance = noiseTolerance; }

    public Integer getGuests() { return guests; }
    public void setGuests(Integer guests) { this.guests = guests; }

    public Boolean getSmokingOk() { return smokingOk; }
    public void setSmokingOk(Boolean smokingOk) { this.smokingOk = smokingOk; }

    public Boolean getDrinkingOk() { return drinkingOk; }
    public void setDrinkingOk(Boolean drinkingOk) { this.drinkingOk = drinkingOk; }

    public Integer getIntrovert() { return introvert; }
    public void setIntrovert(Integer introvert) { this.introvert = introvert; }
}
