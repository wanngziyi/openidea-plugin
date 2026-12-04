package io.openidea.sql.fixture;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.Table;
import java.math.BigDecimal;

@Table("sql_trace_probe")
public class Model {
    @Id private Long id;
    private String note;
    private BigDecimal amount;
    private Boolean enabled;
    public Long getId(){return id;} public void setId(Long value){id=value;}
    public String getNote(){return note;} public void setNote(String value){note=value;}
    public BigDecimal getAmount(){return amount;} public void setAmount(BigDecimal value){amount=value;}
    public Boolean getEnabled(){return enabled;} public void setEnabled(Boolean value){enabled=value;}
}
