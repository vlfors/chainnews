package dev.vlfors.chainnews.causality.internal.application.analysis;

/** Common analyzer contract; free of provider and framework types. */
public interface RelationAnalyzer<I extends RelationAnalysisInput, O extends RelationAnalysisOutput> {
    AnalyzerDescriptor descriptor();

    O analyze(I input);
}
