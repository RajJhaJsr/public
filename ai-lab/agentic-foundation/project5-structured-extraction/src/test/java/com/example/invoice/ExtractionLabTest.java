package com.example.invoice;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import com.example.invoice.core.*;

class ExtractionLabTest {
    @Test void core() throws Exception {CoreChecks.run();}
    @Test void typed(){assertThat(ExtractionLab.typed(false).supplier()).isEqualTo("Acme");}
    @Test void nativeSchema(){assertThat(ExtractionLab.typed(true).invoiceId()).isEqualTo("INV-100");}
    @Test void schemaRetry(){assertThat(ExtractionLab.schemaRetry().lineCount()).isEqualTo(1);}
    @Test void forced(){assertThat(ExtractionLab.tool(ExtractionLab.Mode.FORCED,false,false).tool()).isEqualTo("extract_metadata");}
    @Test void anyCredit(){assertThat(ExtractionLab.tool(ExtractionLab.Mode.ANY,true,false).tool()).isEqualTo("extract_credit_note");}
    @Test void none(){assertThat(ExtractionLab.tool(ExtractionLab.Mode.NONE,false,false).tool()).isNull();}
    @Test void forcedViolation(){assertThatThrownBy(()->ExtractionLab.tool(ExtractionLab.Mode.FORCED,true,true)).isInstanceOf(IllegalStateException.class).hasMessageContaining("Forced tool mismatch");}
    @Test void semanticRetry(){assertThat(ExtractionLab.correction(Prompts.STANDARD,ExtractionLab.STANDARD,ExtractionLab.WRONG,ExtractionLab.GOOD,3).status()).isEqualTo("VALID");}
    @Test void allStages() throws Exception {var lab=new ExtractionLab();for(int i=1;i<=26;i++)lab.run(i);}
}
