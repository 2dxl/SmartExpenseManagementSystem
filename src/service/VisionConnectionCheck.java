package service;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
import llm.VisionLlmClient;

/** 금융 데이터 대신 생성한 숫자 그림으로 사진 요청·읽기를 확인합니다. */
public final class VisionConnectionCheck {
    private VisionConnectionCheck(){}
    public static String check(VisionLlmClient client)throws Exception{
        Path file=Files.createTempFile("vision-check-",".png");
        try{
            BufferedImage image=new BufferedImage(500,200,BufferedImage.TYPE_INT_RGB);Graphics2D g=image.createGraphics();
            g.setColor(Color.WHITE);g.fillRect(0,0,500,200);g.setColor(Color.BLACK);g.setFont(new Font("SansSerif",Font.BOLD,120));g.drawString("6832",65,145);g.dispose();
            ImageIO.write(image,"png",file.toFile());
            String answer=client.askWithImage("이미지의 글자를 읽으세요.","첨부한 그림에 적힌 숫자 네 자리만 답하세요.",file);
            if(answer==null||!answer.replaceAll("[^0-9]","").equals("6832"))
                throw new IllegalStateException("요청 응답은 받았지만 그림의 숫자를 확인하지 못했습니다. 모델 이미지 지원 여부와 응답을 확인하세요.");
            return "이미지 요청 확인 성공 · 테스트 그림의 숫자를 읽었습니다. 실제 영수증 정확도는 별도 확인이 필요합니다.";
        }finally{Files.deleteIfExists(file);}
    }
}
