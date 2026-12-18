package com.example.raglab;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("lab")
public record LabProperties(@DefaultValue("1800") int maxChildCharacters,
        @DefaultValue("10000") int maxParentCharacters, @DefaultValue("22000") int maxContextCharacters,
        @DefaultValue("0.15") double vectorMinScore) {
    public LabProperties {
        if (maxChildCharacters < 100 || maxParentCharacters < maxChildCharacters
                || maxContextCharacters < 100 || vectorMinScore < 0 || vectorMinScore > 1)
            throw new IllegalArgumentException("Invalid lab chunk/context limits or vector score threshold");
    }
}
