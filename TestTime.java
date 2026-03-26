import java.time.LocalTime;
import java.time.Duration;

public class TestTime {
    public static void main(String[] args) {
        LocalTime time = LocalTime.of(9, 30);
        System.out.println("原始时间: " + time);
        
        LocalTime plus24 = time.plusHours(24);
        System.out.println("加24小时后: " + plus24);
        
        // 测试时间比较
        LocalTime now = LocalTime.of(14, 30);
        System.out.println("当前时间: " + now);
        System.out.println("now < plus24: " + now.isBefore(plus24));
        
        // 计算时间差
        Duration duration = Duration.between(now, plus24);
        System.out.println("时间差(小时): " + duration.toHours());
        System.out.println("时间差(分钟): " + duration.toMinutes());
    }
}
