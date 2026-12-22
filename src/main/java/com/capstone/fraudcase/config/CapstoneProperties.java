package com.capstone.fraudcase.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration for the capstone. Thresholds and rule tuning live in
 * configuration, never hard-coded in policy-sensitive logic.
 */
@ConfigurationProperties(prefix = "capstone")
public class CapstoneProperties {

    /** llm | rules */
    private String processorMode = "rules";

    private boolean humanReviewRequired = true;

    private final Retrieval retrieval = new Retrieval();
    private final Tools tools = new Tools();
    private final Memory memory = new Memory();
    private final Safety safety = new Safety();
    private final Knowledge knowledge = new Knowledge();
    private final LangChain4j langchain4j = new LangChain4j();

    public static class Retrieval {
        private int topK = 4;
        private double similarityThreshold = 0.30;

        public int getTopK() {
            return topK;
        }

        public void setTopK(int topK) {
            this.topK = topK;
        }

        public double getSimilarityThreshold() {
            return similarityThreshold;
        }

        public void setSimilarityThreshold(double similarityThreshold) {
            this.similarityThreshold = similarityThreshold;
        }
    }

    public static class Tools {
        private String deterministicSeed = "training-v1";

        public String getDeterministicSeed() {
            return deterministicSeed;
        }

        public void setDeterministicSeed(String deterministicSeed) {
            this.deterministicSeed = deterministicSeed;
        }
    }

    public static class Memory {
        private int windowSize = 20;

        public int getWindowSize() {
            return windowSize;
        }

        public void setWindowSize(int windowSize) {
            this.windowSize = windowSize;
        }
    }

    public static class Safety {
        private boolean allowFinancialActions = false;
        private boolean allowCustomerContact = false;

        public boolean isAllowFinancialActions() {
            return allowFinancialActions;
        }

        public void setAllowFinancialActions(boolean allowFinancialActions) {
            this.allowFinancialActions = allowFinancialActions;
        }

        public boolean isAllowCustomerContact() {
            return allowCustomerContact;
        }

        public void setAllowCustomerContact(boolean allowCustomerContact) {
            this.allowCustomerContact = allowCustomerContact;
        }
    }

    public static class Knowledge {
        private String directory = "classpath:knowledge/";

        public String getDirectory() {
            return directory;
        }

        public void setDirectory(String directory) {
            this.directory = directory;
        }
    }

    public static class LangChain4j {
        private String apiKey = "";
        private String modelName = "gpt-4o-mini";
        private int timeoutSeconds = 30;
        private int maxRetries = 1;

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getModelName() {
            return modelName;
        }

        public void setModelName(String modelName) {
            this.modelName = modelName;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }

        public int getMaxRetries() {
            return maxRetries;
        }

        public void setMaxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
        }
    }

    public String getProcessorMode() {
        return processorMode;
    }

    public void setProcessorMode(String processorMode) {
        this.processorMode = processorMode;
    }

    public boolean isHumanReviewRequired() {
        return humanReviewRequired;
    }

    public void setHumanReviewRequired(boolean humanReviewRequired) {
        this.humanReviewRequired = humanReviewRequired;
    }

    public Retrieval getRetrieval() {
        return retrieval;
    }

    public Tools getTools() {
        return tools;
    }

    public Memory getMemory() {
        return memory;
    }

    public Safety getSafety() {
        return safety;
    }

    public Knowledge getKnowledge() {
        return knowledge;
    }

    public LangChain4j getLangchain4j() {
        return langchain4j;
    }
}
