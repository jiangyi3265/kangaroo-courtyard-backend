package com.ruoyi.kangaroo.support;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Random;
import javax.imageio.ImageIO;
import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WxKfMediaTest {
    @Test void normalizesWebpGifAndPngForWechat() throws Exception {
        byte[] webp=Base64.getDecoder().decode("UklGRjwAAABXRUJQVlA4IDAAAADQAQCdASoCAAMAAUAmJaACdLoB+AADsAD+8ut//NgVzXPv9//S4P0uD9Lg/9KQAAA=");
        WxKfMedia.Picture pic=WxKfMedia.prepare(webp);
        assertEquals(2,pic.width); assertEquals(3,pic.height); assertEquals("image/jpeg",pic.mime);
        for(String type:new String[]{"gif","png","jpg"}) {
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            assertTrue(ImageIO.write(new BufferedImage(8,9,BufferedImage.TYPE_INT_RGB),type,out));
            pic=WxKfMedia.prepare(out.toByteArray()); assertEquals(8,pic.width); assertEquals(9,pic.height);
            assertEquals(255,pic.bytes[0]&255); assertEquals(216,pic.bytes[1]&255);
        }
        assertThrows(ServiceException.class,()->WxKfMedia.prepare(new byte[16]));
        assertThrows(ServiceException.class,()->WxKfMedia.prepare(new byte[WxKfMedia.MAX_INPUT+1]));
    }
    @Test void resizesLargePhotoToDocumentedUploadBudget() throws Exception {
        BufferedImage image=new BufferedImage(2300,2200,BufferedImage.TYPE_INT_RGB);
        Random noise=new Random(123);
        int[] row=new int[image.getWidth()];
        for(int y=0;y<image.getHeight();y++) {
            for(int x=0;x<row.length;x++) row[x]=noise.nextInt();
            image.setRGB(0,y,row.length,1,row,0,row.length);
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream(); ImageIO.write(image,"jpg",out);
        assertTrue(out.size()>2*1024*1024);
        WxKfMedia.Picture pic=WxKfMedia.prepare(out.toByteArray());
        assertTrue(pic.bytes.length<=2*1024*1024); assertTrue(pic.width<image.getWidth());
    }
}
