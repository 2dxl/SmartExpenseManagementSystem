package llm;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.*;
import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

/** 기존 학교 endpoint/키에 OpenAI 호환 image_url 요청을 보냅니다. 학교의 이미지 지원은 별도로 확인해야 합니다. */
public final class SchoolVisionClient extends LocalLlmClient implements VisionLlmClient {
    public SchoolVisionClient(String endpoint,String model,Duration timeout,String key){super(endpoint,model,timeout,key);this.visionModel=model.trim();}
    private final String visionModel;
    public SchoolVisionClient(String endpoint,String model,String key){
        this(endpoint,model,Duration.ofSeconds(60),key);
    }
    public static SchoolVisionClient forImagesFromConfig(){return forImagesFromEnvFile(Paths.get(".env"));}
    public static SchoolVisionClient forImagesFromEnvFile(Path env){
        Map<String,String> config=loadDotEnv(env);
        String key=firstNonBlank(config.get(SUNMOON_API_KEY_ENV),System.getenv(SUNMOON_API_KEY_ENV));
        if(key==null)throw new IllegalArgumentException("학교 API 키가 없습니다. .env의 SUNMOON_LLM_API_KEY를 확인하세요.");
        String model=firstNonBlank(config.get("SUNMOON_LLM_VISION_MODEL"),System.getenv("SUNMOON_LLM_VISION_MODEL"),
            config.get(SUNMOON_MODEL_ENV),System.getenv(SUNMOON_MODEL_ENV),SUNMOON_DEFAULT_MODEL);
        return new SchoolVisionClient(SUNMOON_LLM_ENDPOINT,model,key);
    }
    @Override public String askWithImage(String systemPrompt,String userText,Path image)throws IOException{
        if(userText==null||userText.isBlank())throw new IllegalArgumentException("이미지 요청 설명이 필요합니다.");
        String dataUrl="data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(imageBytes(image));
        String body="{\"model\":\""+escapeJson(visionModel)+"\",\"messages\":["+
            "{\"role\":\"system\",\"content\":\""+escapeJson(systemPrompt==null?"":systemPrompt)+"\"},"+
            "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\""+escapeJson(userText)+"\"},"+
            "{\"type\":\"image_url\",\"image_url\":{\"url\":\""+dataUrl+"\"}}]}]}";
        try{return sendRequestBody(body);}
        catch(IllegalStateException e){
            // 서버 오류가 요청 전체(Base64·키 등)를 되돌려 주어도 화면에 그대로 출력하지 않습니다.
            String message=String.valueOf(e.getMessage());Matcher status=Pattern.compile("HTTP (\\d{3})").matcher(message);
            if(status.find()){
                int code=Integer.parseInt(status.group(1));
                if(code==401||code==403)throw new IllegalStateException("이미지 요청 인증 실패 (HTTP "+code+"). API 키와 모델 접근 권한을 확인하세요.");
                if(code==413)throw new IllegalStateException("사진 요청 크기가 서버 제한을 초과했습니다 (HTTP 413). 더 작은 사진으로 시도하세요.");
                if(code==400||code==404||code==415||code==422)throw new IllegalStateException("학교 서버가 이미지 요청을 거부했습니다 (HTTP "+code+"). 현재 모델의 이미지 입력 및 image_url 지원 여부를 확인하세요. 필요하면 SUNMOON_LLM_VISION_MODEL을 학교에서 제공한 모델명으로 설정하세요.");
                throw new IllegalStateException("학교 이미지 API 오류 (HTTP "+code+"). 서버 상태·사용 한도를 확인하세요.");
            }
            if(message.contains("시간")||message.contains("연결")||message.contains("중단"))
                throw new IllegalStateException("학교 이미지 요청의 연결·응답 시간 제한 또는 중단 오류입니다. 네트워크와 서버 상태를 확인하세요.");
            throw new IllegalStateException("학교 이미지 응답을 읽지 못했습니다. 응답 형식과 이미지 지원 여부를 확인하세요.");
        }
    }
    private static byte[] imageBytes(Path path)throws IOException{
        if(path==null||!Files.isRegularFile(path))throw new IOException("이미지 파일이 없습니다.");
        String name=path.getFileName().toString().toLowerCase(Locale.ROOT);
        if(!(name.endsWith(".png")||name.endsWith(".jpg")||name.endsWith(".jpeg")))throw new IOException("PNG 또는 JPG 이미지를 선택하세요.");
        if(Files.size(path)>20L*1024*1024)throw new IOException("20MB 이하 사진을 선택하세요.");
        BufferedImage input;
        try(ImageInputStream stream=ImageIO.createImageInputStream(path.toFile())){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext())throw new IOException("손상되었거나 읽을 수 없는 사진입니다.");
            ImageReader reader=readers.next();
            try{
                reader.setInput(stream);int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<=0||h<=0||(long)w*h>32_000_000)throw new IOException("3200만 화소 이하 사진을 선택하세요.");
                input=reader.read(0);
            }finally{reader.dispose();}
        }
        double scale=Math.min(1,Math.min(2000.0/input.getWidth(),5000.0/input.getHeight()));
        int w=Math.max(1,(int)(input.getWidth()*scale)),h=Math.max(1,(int)(input.getHeight()*scale));
        BufferedImage output=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=output.createGraphics();g.setColor(Color.WHITE);g.fillRect(0,0,w,h);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(input,0,0,w,h,null);g.dispose();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageWriter writer=ImageIO.getImageWritersByFormatName("jpeg").next();
        try(ImageOutputStream stream=ImageIO.createImageOutputStream(bytes)){
            writer.setOutput(stream);ImageWriteParam params=writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);params.setCompressionQuality(.92f);
            writer.write(null,new IIOImage(output,null,null),params);
        }finally{writer.dispose();}
        if(bytes.size()>12*1024*1024)throw new IOException("전송용 사진이 너무 큽니다. 영수증 부분만 잘라 다시 시도하세요.");
        return bytes.toByteArray();
    }
}
