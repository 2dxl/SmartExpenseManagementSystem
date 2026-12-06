package llm;

import java.io.IOException;
import java.nio.file.Path;

@FunctionalInterface
public interface VisionLlmClient {
    String askWithImage(String systemPrompt,String userText,Path image)throws IOException;
}
