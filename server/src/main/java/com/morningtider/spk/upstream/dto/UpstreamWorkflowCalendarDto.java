package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import java.util.List;

/**
 * 流水线触发节点的日历规则和服务端计算结果。
 */
public record UpstreamWorkflowCalendarDto(Frequency frequency,
    Integer hour,
    Integer minute,
    List<Integer> weekdays,
    Integer monthDay,
    String zone,
    String cron,
    Long nextCheckAt,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonDeserialize(using = IntervalMinutes.class)
    Integer intervalMinutes) {
    public enum Frequency {
        PLATFORM,
        HOURLY,
        DAILY,
        WEEKLY,
        MONTHLY,
        INTERVAL,
        CRON,
    }

    /** 防止 Jackson 将小数截断后意外缩短检测周期。 */
    public static final class IntervalMinutes
        extends JsonDeserializer<Integer>
    {

        @Override
        public Integer deserialize(JsonParser parser,
            DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class,
                    "固定间隔必须为整数分钟");
            }
            return parser.getIntValue();
        }
    }
}
