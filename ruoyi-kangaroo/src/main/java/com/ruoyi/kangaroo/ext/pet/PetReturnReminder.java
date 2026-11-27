package com.ruoyi.kangaroo.ext.pet;

import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.service.IKgMessageService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Map;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;

/** Claim and deliver each due notification in one database transaction across workers. */
@Component
@ConditionalOnProperty(name="kangaroo.travel-pet.enabled",havingValue="true")
class PetReturnReminder {
    private final KgJdbc db;
    private final IKgMessageService messages;
    private final TransactionTemplate transactions;
    PetReturnReminder(KgJdbc db,IKgMessageService messages,TransactionTemplate transactions){
        this.db=db;this.messages=messages;this.transactions=transactions;
    }
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void notifyDue(){
        long now=System.currentTimeMillis();
        for(Map<String,Object> row:db.list("select user_id from kg_travel_pet where notify_due<=:now order by notify_due limit 80",p("now",now))){
            long uid=((Number)row.get("userId")).longValue();
            transactions.execute(status->{
                if(db.update("update kg_travel_pet set notify_due=null where user_id=:u and notify_due<=:now",p("u",uid,"now",now))==1)
                    messages.send(uid,"user","system","旅行袋鼠回家了","小行囊放在地毯上，去看看带回了什么。","pet_home",uid,"/pages/pet/index");
                return null;
            });
        }
    }
}
