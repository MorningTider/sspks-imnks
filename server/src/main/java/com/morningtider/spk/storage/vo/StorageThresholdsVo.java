package com.morningtider.spk.storage.vo;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.storage.exception.StorageErrorCode;
import com.morningtider.spk.storage.exception.StorageException;

/** 仅接收明确的整数值，防止遗漏字段或小数导致阈值被关闭。 */
public record StorageThresholdsVo(int volumeGib, int workerGib, long revision) {
    @JsonCreator
    private static StorageThresholdsVo read(@JsonProperty("volumeGib") JsonNode volume,
        @JsonProperty("workerGib") JsonNode worker,
        @JsonProperty("revision") JsonNode revision) {
        if (invalid(volume) ||
            invalid(worker) ||
            revision == null ||
            !revision.isIntegralNumber() ||
            !revision.canConvertToLong()) throw new StorageException(StorageErrorCode.INVALID);
        return new StorageThresholdsVo(volume.intValue(),
            worker.intValue(),
            revision.longValue());
    }

    private static boolean invalid(JsonNode value) {
        return (value == null ||
            !value.isIntegralNumber() ||
            !value.canConvertToInt());
    }
}
