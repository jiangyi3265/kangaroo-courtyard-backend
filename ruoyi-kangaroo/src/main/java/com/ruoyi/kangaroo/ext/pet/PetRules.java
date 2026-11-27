package com.ruoyi.kangaroo.ext.pet;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import java.time.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

final class PetRules {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final List<String> TOOLS = Arrays.asList("map","satchel","camera","horn");
    static final List<String> DECOR = Arrays.asList("hat","scarf","flower","stars","sea");
    static final String[] LEVELS = {"幼崽鼠","小袋鼠","袋鼠","大袋鼠","巨袋鼠","袋鼠王"};
    static final int[] SLOTS = {1,2,2,3,3,4};
    static final int[] PRICES = {20,30,25,15};
    static final int[] HOURS = {2,6,12,24};
    static final String[][] TITLES = {{"初来乍到","庭院常客","百日守候","岁月旅人"},{"短途游侠","轨迹猎人","流浪大师","时空旅者"},{"拾光者","图鉴收藏家","九州行者"}};
    static final int[][] STEPS = {{7,30,100,365},{10,50,100,500},{5,15,30}};
    static String day(long ms) { return Instant.ofEpochMilli(ms).atZone(ZONE).toLocalDate().toString(); }
    static long days(long from, long to) {
        return java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(day(from)),LocalDate.parse(day(to)));
    }
    static int roll(int low, int high) { return ThreadLocalRandom.current().nextInt(low,high+1); }
    static String wish(long uid,long now){
        String[] wishes={"specialty","feed","bath"};
        return wishes[Math.floorMod(Objects.hash(uid,day(now)),wishes.length)];
    }
    static String personality(JSONObject pet){
        if(pet.getJSONObject("visits").size()>pet.getIntValue("feedCount"))return "社牛型";
        return pet.getIntValue("feedCount")>pet.getIntValue("trips")?"吃货型":"路痴型";
    }
    static void require(boolean yes,String message) { if (!yes) throw new ServiceException(message); }
    static void add(JSONObject pet,String key,int delta) { pet.put(key,pet.getIntValue(key)+delta); }
    static void cost(JSONObject pet,int grass) {
        require(pet.getIntValue("grass") >= grass,"幸运草还不够");
        add(pet,"grass",-grass);
    }
    static String petName(String v) {
        String name=v==null?"":v.trim();
        require(!name.isEmpty() && name.codePointCount(0,name.length())<=6 && name.codePoints().noneMatch(Character::isISOControl),"名字需要 1–6 个字");
        return name;
    }
    static int price(String item) {
        int i=TOOLS.indexOf(item);
        if(i>=0)return PRICES[i];
        if(DECOR.contains(item))return 25;
        if("speed".equals(item))return 15;
        if("shield".equals(item))return 10;
        throw new ServiceException("找不到这件物品");
    }
    static List<String> titles(long days,int trips,int cities) {
        long[] progress={days,trips,cities};
        List<String> result=new ArrayList<>();
        for(int g=0;g<STEPS.length;g++) for(int i=0;i<STEPS[g].length;i++)
            if(progress[g]>=STEPS[g][i])result.add(TITLES[g][i]);
        return result;
    }
    private PetRules() {}
}
