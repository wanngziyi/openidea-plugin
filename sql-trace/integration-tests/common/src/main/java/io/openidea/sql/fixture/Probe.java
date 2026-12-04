package io.openidea.sql.fixture;

import java.math.BigDecimal;

public class Probe {
    private Long id;
    private String note;
    private BigDecimal amount;
    private Boolean enabled;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }

    public static Probe fixture() {
        Probe probe = new Probe();
        probe.setId(7L); probe.setNote(Support.NOTE); probe.setAmount(Support.AMOUNT); probe.setEnabled(true);
        return probe;
    }
}
